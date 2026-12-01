package app.veil.engine

import app.veil.crypto.VeilCrypto
import app.veil.data.AttachmentRecord
import app.veil.data.ContactRecord
import app.veil.data.ContactRepository
import app.veil.data.ConversationRecord
import app.veil.data.InviteManager
import app.veil.protocol.CanonicalJson
import app.veil.protocol.ContactCard
import app.veil.protocol.Encoding
import app.veil.protocol.Envelope
import app.veil.protocol.PairingAcceptPayload
import app.veil.log.VeilLog
import app.veil.protocol.PairingRequestPayload
import app.veil.protocol.Signing

class PairingHandler(
    private val context: HandlerContext,
    private val importInvite: suspend (String) -> Unit
) : FeatureHandler {
    override val types = setOf(Envelope.TYPE_PAIRING_REQUEST, Envelope.TYPE_PAIRING_ACCEPT)

    override suspend fun handle(envelope: Envelope) {
        when (envelope.type) {
            Envelope.TYPE_PAIRING_REQUEST -> handleRequest(envelope)
            Envelope.TYPE_PAIRING_ACCEPT -> handleAccept(envelope)
        }
    }

    private suspend fun handleRequest(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(
            PairingRequestPayload.serializer(), envelope.payload
        )
        ContactRepository.validateCard(payload.card)
        require(payload.card.userId == envelope.senderId)
        require(context.messages.canAcceptIncoming(envelope.senderId, envelope.scope, envelope.counter))
        require(context.contacts.get(envelope.senderId) == null) { "Contact is already paired" }
        val torPrivate = Encoding.decodeBase32(payload.torClientAuthPrivate)
        require(torPrivate.size == 32)
        // Single-use check: the invite is marked consumed even though its key is not stored.
        context.invites.consume(payload.inviteId, payload.pairingSecret, envelope.senderId)
        val outboundAuthKey = "out:${envelope.senderId}"
        val inboundAuthKey = "in:${envelope.senderId}"
        val inviteAuthKey = "in:invite:${payload.inviteId}"
        var contactAdded = false
        VeilLog.i(
            VeilLog.ENGINE,
            "pairing request received for ${VeilLog.onion(payload.card.onionAddress)}; invite ${payload.inviteId}"
        )
        try {
            context.clientAuth.install(payload.card.onionAddress, torPrivate, outboundAuthKey)
            // No client-authorization entry is written for our own onion service: another entry per
            // contact for the same address makes tor refuse to start on the next launch.
            val contact = context.contacts.add(
                payload.card, torPrivate, outboundAuthKey, inboundAuthKey
            )
            contactAdded = true
            VeilLog.i(VeilLog.ENGINE, "pairing request accepted; contact stored")
            context.messages.ensureDirectConversation(contact)
            context.invites.deleteInvite(payload.inviteId)
            runCatching { context.clientAuth.revoke(inviteAuthKey) }
        } catch (error: Exception) {
            VeilLog.e(VeilLog.ENGINE, "could not accept the pairing request", error)
            if (!contactAdded) context.invites.releaseInvite(payload.inviteId)
            runCatching { context.clientAuth.revoke(outboundAuthKey) }
            runCatching { context.clientAuth.revoke(inboundAuthKey) }
            throw error
        }
        context.acceptControl(envelope)
        val responseCard = context.invites.responseCard(envelope.senderId)
            ?: context.invites.createLocalCard().also { context.invites.saveResponseCard(envelope.senderId, it) }
        val answered = context.sendSigned(
            envelope.senderId,
            Envelope.TYPE_PAIRING_ACCEPT,
            Signing.payload(PairingAcceptPayload(responseCard), PairingAcceptPayload.serializer())
        )
        if (answered) {
            VeilLog.i(VeilLog.ENGINE, "pairing accept sent back to the new contact")
        } else {
            VeilLog.w(VeilLog.ENGINE, "pairing accept could not be delivered yet")
        }
    }

    private suspend fun handleAccept(envelope: Envelope) {
        VeilLog.i(VeilLog.ENGINE, "pairing accept received from ${VeilLog.onion(envelope.senderId)}")
        val pending = context.invites.pendingInvite() ?: error("No pending invite")
        require(pending.payload.card.userId == envelope.senderId)
        require(context.messages.canAcceptIncoming(envelope.senderId, envelope.scope, envelope.counter))
        val payload = CanonicalJson.json.decodeFromJsonElement(
            PairingAcceptPayload.serializer(), envelope.payload
        )
        ContactRepository.validateCard(payload.card)
        require(payload.card.userId == pending.payload.card.userId)
        require(payload.card.identityKey == pending.payload.card.identityKey)
        require(payload.card.signingKey == pending.payload.card.signingKey)
        val local = context.invites.pairingLocal() ?: error("Missing local pairing state")
        val torPrivate = Encoding.decodeBase32(pending.payload.torClientAuthPrivate)
        val contact = context.contacts.add(
            payload.card, torPrivate, "out:${envelope.senderId}", local.inboundAuthKey
        )
        context.messages.ensureDirectConversation(contact)
        context.acceptControl(envelope)
        context.invites.clearPending()
        context.invites.clearPairingLocal()
        VeilLog.i(VeilLog.ENGINE, "pairing complete; contact available")
    }
}
