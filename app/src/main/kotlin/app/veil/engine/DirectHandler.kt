package app.veil.engine

import app.veil.data.ConversationRecord
import app.veil.data.MessageRecord
import app.veil.protocol.AckPayload
import app.veil.protocol.CanonicalJson
import app.veil.protocol.ChatPayload
import app.veil.protocol.Envelope
import app.veil.protocol.ReactionPayload
import app.veil.protocol.Signing

class DirectHandler(private val context: HandlerContext) : FeatureHandler {
    override val types = setOf(
        Envelope.TYPE_CHAT, Envelope.TYPE_ACK, Envelope.TYPE_PING, Envelope.TYPE_PONG, Envelope.TYPE_REACTION
    )

    override suspend fun handle(envelope: Envelope) {
        val contact = context.contacts.get(envelope.senderId) ?: error("Unknown contact")
        if (envelope.type in setOf(Envelope.TYPE_CHAT, Envelope.TYPE_REACTION)) {
            require(contact.verified) { "Contact is not verified" }
        }
        when (envelope.type) {
            Envelope.TYPE_CHAT -> handleChat(envelope, contact)
            Envelope.TYPE_ACK -> {
                val payload = CanonicalJson.json.decodeFromJsonElement(AckPayload.serializer(), envelope.payload)
                require(payload.conversationId == ConversationRecord.directId(envelope.senderId))
                val target = context.messages.messages(payload.conversationId).value.firstOrNull {
                    it.id == payload.targetMessageId && it.outgoing
                }
                if (target != null && context.acceptControl(envelope)) {
                    context.messages.markDelivered(payload.targetMessageId)
                }
            }
            Envelope.TYPE_PING -> {
                if (context.acceptControl(envelope)) context.sendSigned(
                    envelope.senderId, Envelope.TYPE_PONG, kotlinx.serialization.json.JsonObject(emptyMap())
                )
            }
            Envelope.TYPE_PONG -> context.acceptControl(envelope)
            Envelope.TYPE_REACTION -> handleReaction(envelope)
        }
    }

    private suspend fun handleChat(envelope: Envelope, contact: app.veil.data.ContactRecord) {
        val payload = CanonicalJson.json.decodeFromJsonElement(ChatPayload.serializer(), envelope.payload)
        require(payload.conversationId == ConversationRecord.directId(envelope.senderId))
        val inserted = context.messages.insertIncoming(
            payload.conversationId, envelope.senderId, envelope.messageId, envelope.counter,
            envelope.timestamp, payload.body, scope = envelope.scope
        )
        if (inserted) {
            val message = context.messages.messages(payload.conversationId).value.firstOrNull { it.id == envelope.messageId }
            if (message != null) context.notifications.notifyMessage(message, contact.displayName, contact.displayName, null)
            context.sendSigned(
                envelope.senderId, Envelope.TYPE_ACK,
                Signing.payload(AckPayload(envelope.messageId, payload.conversationId), AckPayload.serializer())
            )
        }
    }

    private suspend fun handleReaction(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(ReactionPayload.serializer(), envelope.payload)
        val conversationId = ConversationRecord.directId(envelope.senderId)
        require(payload.conversationId == conversationId)
        require(context.messages.messages(conversationId).value.any { it.id == payload.targetMessageId })
        if (context.acceptControl(envelope)) {
            context.media.addReaction(payload.targetMessageId, envelope.senderId, payload.emoji)
        }
    }
}
