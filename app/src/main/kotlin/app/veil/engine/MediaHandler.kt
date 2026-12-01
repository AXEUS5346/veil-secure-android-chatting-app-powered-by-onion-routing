package app.veil.engine

import app.veil.data.AttachmentRecord
import app.veil.data.ConversationRecord
import app.veil.protocol.CanonicalJson
import app.veil.protocol.Envelope
import app.veil.protocol.MediaChunkPayload
import app.veil.protocol.MediaCompletePayload
import app.veil.protocol.MediaMetaPayload
import app.veil.protocol.Signing

class MediaHandler(private val context: HandlerContext) : FeatureHandler {
    override val types = setOf(
        Envelope.TYPE_MEDIA_META, Envelope.TYPE_MEDIA_CHUNK, Envelope.TYPE_MEDIA_COMPLETE
    )

    override suspend fun handle(envelope: Envelope) {
        val contact = context.contacts.require(envelope.senderId)
        require(contact.verified) { "Contact is not verified" }
        when (envelope.type) {
            Envelope.TYPE_MEDIA_META -> handleMeta(envelope, contact.displayName)
            Envelope.TYPE_MEDIA_CHUNK -> handleChunk(envelope)
            Envelope.TYPE_MEDIA_COMPLETE -> handleComplete(envelope, contact.displayName)
        }
    }

    private suspend fun handleMeta(envelope: Envelope, senderName: String) {
        val payload = CanonicalJson.json.decodeFromJsonElement(MediaMetaPayload.serializer(), envelope.payload)
        require(payload.conversationId == ConversationRecord.directId(envelope.senderId))
        require(context.messages.canAcceptIncoming(envelope.senderId, envelope.scope, envelope.counter))
        val result = context.media.beginIncoming(payload, envelope.senderId)
        if (result.alreadyComplete) return
        val inserted = context.messages.insertIncoming(
            payload.conversationId, envelope.senderId, envelope.messageId, envelope.counter,
            envelope.timestamp, payload.caption, allowBlank = true, scope = envelope.scope
        )
        if (inserted) context.media.attachToMessage(envelope.messageId, payload.attachmentId)
    }

    private suspend fun handleChunk(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(MediaChunkPayload.serializer(), envelope.payload)
        val attachment = context.media.get(payload.attachmentId) ?: return
        require(attachment.conversationId == ConversationRecord.directId(envelope.senderId))
        require(attachment.senderId == envelope.senderId)
        val encrypted = Encoding.decodeBase64Url(payload.data)
        if (context.media.appendChunk(payload.attachmentId, envelope.senderId, payload.index, encrypted)) {
            context.acceptControl(envelope)
        }
    }

    private suspend fun handleComplete(envelope: Envelope, senderName: String) {
        val payload = CanonicalJson.json.decodeFromJsonElement(MediaCompletePayload.serializer(), envelope.payload)
        val attachment = context.media.get(payload.attachmentId) ?: return
        require(attachment.conversationId == ConversationRecord.directId(envelope.senderId))
        require(attachment.senderId == envelope.senderId)
        if (context.media.complete(payload.attachmentId) && context.acceptControl(envelope)) {
            val message = context.messages.messages(attachment.conversationId).value.firstOrNull {
                context.media.attachmentForMessage(it.id)?.id == attachment.id
            }
            if (message != null) context.notifications.notifyMessage(message, senderName, senderName, attachment)
        }
    }
}

private object Encoding {
    fun decodeBase64Url(value: String): ByteArray = app.veil.protocol.Encoding.decodeBase64Url(value)
}
