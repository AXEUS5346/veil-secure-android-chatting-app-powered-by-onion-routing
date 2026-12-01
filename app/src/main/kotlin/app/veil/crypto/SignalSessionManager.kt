package app.veil.crypto

import app.veil.data.ContactRecord
import app.veil.data.InviteManager
import app.veil.data.SignalStore
import app.veil.protocol.ContactCard
import app.veil.protocol.Limits
import app.veil.protocol.WireFrame
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import java.util.concurrent.ConcurrentHashMap

class SignalSessionManager(
    private val store: SignalStore,
    private val inviteManager: InviteManager
) {
    private val locks = ConcurrentHashMap<String, Any>()

    fun initiate(card: ContactCard) {
        val address = address(card.userId)
        synchronized(lock(card.userId)) {
            if (!store.containsSession(address)) {
                SessionBuilder(store, address).process(inviteManager.toSignalBundle(card))
            }
            val actual = store.getIdentity(address)
            check(actual == IdentityKey(app.veil.protocol.Encoding.decodeBase64Url(card.identityKey))) {
                "Signal identity mismatch"
            }
        }
    }

    fun initiate(contact: ContactRecord) = initiate(contact.card())

    fun encrypt(userId: String, plaintext: ByteArray): WireFrame.Decoded = synchronized(lock(userId)) {
        val address = address(userId)
        val cipher = SessionCipher(store, address)
        val message = cipher.encrypt(plaintext)
        val kind = if (message.type == org.signal.libsignal.protocol.message.CiphertextMessage.PREKEY_TYPE) {
            WireFrame.PREKEY
        } else {
            WireFrame.SIGNAL
        }
        WireFrame.Decoded(kind, app.veil.protocol.Encoding.decodeBase64Url(userId), message.serialize())
    }

    fun decrypt(userId: String, frame: WireFrame.Decoded): ByteArray = synchronized(lock(userId)) {
        val address = address(userId)
        val cipher = SessionCipher(store, address)
        when (frame.kind) {
            WireFrame.PREKEY -> cipher.decrypt(PreKeySignalMessage(frame.ciphertext))
            WireFrame.SIGNAL -> cipher.decrypt(SignalMessage(frame.ciphertext))
            else -> error("Unsupported Signal frame")
        }
    }

    fun hasSession(userId: String): Boolean = store.containsSession(address(userId))

    private fun address(userId: String) = SignalProtocolAddress(userId, Limits.DEVICE_ID)
    private fun lock(userId: String) = locks.computeIfAbsent(userId) { Any() }
}
