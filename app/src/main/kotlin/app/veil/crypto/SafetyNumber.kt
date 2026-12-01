package app.veil.crypto

import app.veil.data.ContactRecord
import app.veil.data.LocalIdentity
import app.veil.protocol.Encoding
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

object SafetyNumber {
    private const val ITERATIONS = 5_200

    fun forContact(local: LocalIdentity, remote: ContactRecord): String =
        NumericFingerprintGenerator(ITERATIONS).createFor(
            1,
            Encoding.decodeBase64Url(local.userId),
            local.signalIdentity.publicKey,
            Encoding.decodeBase64Url(remote.userId),
            remote.identityKey
        ).displayableFingerprint.displayText

    fun forCard(local: LocalIdentity, remote: app.veil.protocol.ContactCard): String =
        NumericFingerprintGenerator(ITERATIONS).createFor(
            1,
            Encoding.decodeBase64Url(local.userId),
            local.signalIdentity.publicKey,
            Encoding.decodeBase64Url(remote.userId),
            org.signal.libsignal.protocol.IdentityKey(Encoding.decodeBase64Url(remote.identityKey))
        ).displayableFingerprint.displayText
}
