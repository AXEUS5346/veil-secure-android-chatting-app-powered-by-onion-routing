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
import app.veil.protocol.PairingRejectPayload
import app.veil.log.VeilLog
import app.veil.protocol.PairingRequestPayload
import app.veil.protocol.Signing

class PairingHandler(
    private val context: HandlerContext,
    private val importInvite: suspend (String) -> Unit
) : FeatureHandler {
    override val types = setOf(
        Envelope.TYPE_PAIRING_REQUEST, Envelope.TYPE_PAIRING_ACCEPT, Envelope.TYPE_PAIRING_REJECT
    )

    override suspend fun handle(envelope: Envelope) {
        when (envelope.type) {
            Envelope.TYPE_PAIRING_REQUEST -> handleRequest(envelope)
            Envelope.TYPE_PAIRING_ACCEPT -> handleAccept(envelope)
            Envelope.TYPE_PAIRING_REJECT -> handleReject(envelope)
        }
    }

    private suspend fun handleRequest(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(
            PairingRequestPayload.serializer(), envelope.payload
        )
        try {
            acceptRequest(envelope, payload)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            // Previously a refusal (expired invite, invite used by another device, replay) only
            // ended up in this device's log, while the caller waited for an answer that never came.
            VeilLog.e(VeilLog.ENGINE, "pairing request refused: ${error.message}", error)
            rejectRequest(envelope.senderId, payload.card, error)
        }
    }

    private suspend fun rejectRequest(senderId: String, card: ContactCard, error: Exception) {
        val code = when {
            error.message?.contains("expired", ignoreCase = true) == true -> "invite-expired"
            error.message?.contains("already used", ignoreCase = true) == true -> "invite-used"
            error.message?.contains("Unknown invite", ignoreCase = true) == true -> "unknown-invite"
            else -> "rejected"
        }
        runCatching {
            if (!context.sessions.hasSession(senderId)) context.sessions.initiate(card)
            context.sendSigned(
                senderId,
                Envelope.TYPE_PAIRING_REJECT,
                Signing.payload(PairingRejectPayload(code), PairingRejectPayload.serializer())
            )
            VeilLog.i(VeilLog.ENGINE, "pairing rejection sent back: $code")
        }.onFailure { VeilLog.w(VeilLog.ENGINE, "could not send the pairing rejection", it) }
    }

    private suspend fun acceptRequest(envelope: Envelope, payload: PairingRequestPayload) {
        ContactRepository.validateCard(payload.card)
        require(payload.card.userId == envelope.senderId)
        require(context.messages.canAcceptIncoming(envelope.senderId, envelope.scope, envelope.counter))
        // A request that already paired this device is a retry whose accept was lost: answer it
        // again instead of failing, because the sender keeps resending until it hears back.
        if (context.contacts.get(envelope.senderId) != null) {
            VeilLog.w(VeilLog.ENGINE, "pairing retry for an existing contact; resending the accept")
            answerAccept(envelope.senderId)
            return
        }
        val torPrivate = Encoding.decodeBase32(payload.torClientAuthPrivate)
        require(torPrivate.size == 32)
        // Single-use check: the invite is marked consumed even though its key is not stored.
        val consumedBy = context.invites.consumedBy(payload.inviteId)
        if (consumedBy == envelope.senderId) {
            VeilLog.w(VeilLog.ENGINE, "invite consumed by this sender; resending the accept")
            answerAccept(envelope.senderId)
            return
        }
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
        answerAccept(envelope.senderId)
        context.acceptControl(envelope)
    }

    /** Sends the accept, creating the response card on first use so a retry is byte-identical. */
    private suspend fun answerAccept(senderId: String) {
        val responseCard = context.invites.responseCard(senderId)
            ?: context.invites.createLocalCard().also { context.invites.saveResponseCard(senderId, it) }
        val answered = context.sendSigned(
            senderId,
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

    private suspend fun handleReject(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(
            PairingRejectPayload.serializer(), envelope.payload
        )
        val pending = context.invites.pendingInvite()
        require(pending == null || pending.payload.card.userId == envelope.senderId) {
            "Unexpected pairing rejection"
        }
        VeilLog.e(VeilLog.ENGINE, "pairing refused by the peer: ${payload.code}")
        context.invites.clearPending()
        context.invites.clearPairingLocal()
        context.reportError(rejectMessage(payload.code, pending?.payload?.card?.displayName))
    }

    private fun rejectMessage(code: String, name: String?): String = when (code) {
        "invite-expired" -> "That invite expired. Ask ${name ?: "the other person"} for a new link."
        "invite-used" -> "That invite was already used. Ask ${name ?: "the other person"} for a new link."
        "unknown-invite" -> "The other device no longer knows that invite. Ask for a new link."
        else -> "The other device refused the pairing. Ask for a new link."
    }
}
