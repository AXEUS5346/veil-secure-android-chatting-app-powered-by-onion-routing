package app.veil.engine

import app.veil.crypto.SignalSessionManager
import app.veil.crypto.VeilCrypto
import app.veil.data.ContactRepository
import app.veil.data.GroupRepository
import app.veil.data.IdentityRepository
import app.veil.data.InviteManager
import app.veil.data.MediaRepository
import app.veil.data.MessageRepository
import app.veil.net.PeerTransport
import app.veil.net.TorClientAuth
import app.veil.notifications.NotificationPresenter
import app.veil.protocol.Envelope
import app.veil.protocol.Signing
import kotlinx.serialization.json.JsonObject
import java.util.UUID

interface HandlerContext {
    val identity: IdentityRepository
    val contacts: ContactRepository
    val messages: MessageRepository
    val groups: GroupRepository
    val media: MediaRepository
    val invites: InviteManager
    val sessions: SignalSessionManager
    val transport: PeerTransport
    val clientAuth: TorClientAuth
    val notifications: NotificationPresenter
    val registry: FeatureRegistry

    suspend fun send(userId: String, type: String, payload: JsonObject, messageId: String = UUID.randomUUID().toString()): Boolean
    suspend fun send(envelope: Envelope): Boolean
    fun acceptControl(envelope: Envelope): Boolean
    /** Reports a user-visible failure, such as a peer refusing the pairing request. */
    fun reportError(message: String)
    suspend fun <T> withOutgoingLock(block: suspend (OutgoingScope) -> T): T
    fun disconnect(userId: String)

    interface OutgoingScope {
        suspend fun send(
            userId: String,
            type: String,
            payload: JsonObject,
            messageId: String = UUID.randomUUID().toString(),
            counter: Long? = null
        ): Boolean
        suspend fun send(envelope: Envelope): Boolean
    }
}

suspend fun HandlerContext.sendSigned(
    userId: String,
    type: String,
    payload: JsonObject,
    messageId: String = UUID.randomUUID().toString()
): Boolean {
    val local = identity.requireIdentity()
    return send(userId, type, payload, messageId)
}
