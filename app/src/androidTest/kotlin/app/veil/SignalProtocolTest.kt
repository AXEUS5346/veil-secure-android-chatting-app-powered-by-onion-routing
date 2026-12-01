package app.veil

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.veil.crypto.VeilCrypto
import app.veil.data.ContactRepository
import app.veil.protocol.ContactCard
import app.veil.protocol.Encoding
import app.veil.protocol.Signing
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SignalProtocolTest {
    @Test
    fun pairingAndBidirectionalMessagesWork() {
        val alice = InMemorySignalProtocolStore(IdentityKeyPair.generate(), 101)
        val bob = InMemorySignalProtocolStore(IdentityKeyPair.generate(), 202)
        val aliceAddress = SignalProtocolAddress("alice", 1)
        val bobAddress = SignalProtocolAddress("bob", 1)
        val signedKeyPair = ECKeyPair.generate()
        val validSignedPreKey = SignedPreKeyRecord(
            1, System.currentTimeMillis(), signedKeyPair,
            alice.identityKeyPair.privateKey.calculateSignature(signedKeyPair.publicKey.serialize())
        )
        val preKey = PreKeyRecord(2, ECKeyPair.generate())
        val kyberPair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kyber = KyberPreKeyRecord(
            3, System.currentTimeMillis(), kyberPair,
            alice.identityKeyPair.privateKey.calculateSignature(kyberPair.publicKey.serialize())
        )
        alice.storeSignedPreKey(1, validSignedPreKey)
        alice.storePreKey(2, preKey)
        alice.storeKyberPreKey(3, kyber)

        val bundle = PreKeyBundle(
            101, 1, 2, preKey.keyPair.publicKey, 1,
            validSignedPreKey.keyPair.publicKey, validSignedPreKey.signature,
            alice.identityKeyPair.publicKey, 3, kyber.keyPair.publicKey, kyber.signature
        )
        org.signal.libsignal.protocol.SessionBuilder(bob, aliceAddress).process(bundle)
        val bobCipher = org.signal.libsignal.protocol.SessionCipher(bob, aliceAddress)
        val aliceCipher = org.signal.libsignal.protocol.SessionCipher(alice, bobAddress)
        val first = bobCipher.encrypt("hello Alice".toByteArray())
        assertEquals(org.signal.libsignal.protocol.message.CiphertextMessage.PREKEY_TYPE, first.type)
        val plaintext = aliceCipher.decrypt(org.signal.libsignal.protocol.message.PreKeySignalMessage(first.serialize()))
        assertArrayEquals("hello Alice".toByteArray(), plaintext)
        val reply = aliceCipher.encrypt("hello Bob".toByteArray())
        assertArrayEquals("hello Bob".toByteArray(), bobCipher.decrypt(org.signal.libsignal.protocol.message.SignalMessage(reply.serialize())))
        assertTrue(alice.containsSession(bobAddress))
        assertTrue(bob.containsSession(aliceAddress))
        assertFalse(alice.isTrustedIdentity(bobAddress, IdentityKeyPair.generate().publicKey, org.signal.libsignal.protocol.state.IdentityKeyStore.Direction.RECEIVING))
    }

    @Test
    fun contactCardProofBindsSigningKeyToSignalIdentity() {
        val signalIdentity = IdentityKeyPair.generate()
        val (signingPublic, _) = VeilCrypto.signingKeyPair()
        val unsigned = ContactCard(
            userId = Encoding.userId(signalIdentity.publicKey.serialize()),
            displayName = "Alice",
            onionAddress = "a".repeat(56) + ".onion",
            identityKey = Encoding.base64Url(signalIdentity.publicKey.serialize()),
            signingKey = Encoding.base64Url(signingPublic),
            registrationId = 1,
            signedPreKeyId = 1,
            signedPreKeyPublic = Encoding.base64Url(ByteArray(33) { 1 }),
            signedPreKeySignature = Encoding.base64Url(ByteArray(64)),
            kyberPreKeyId = 1,
            kyberPreKeyPublic = Encoding.base64Url(ByteArray(1_568)),
            kyberPreKeySignature = Encoding.base64Url(ByteArray(64)),
            preKeyId = -1
        )
        val card = unsigned.copy(identitySignature = Encoding.base64Url(
            signalIdentity.privateKey.calculateSignature(Signing.contactCardBytes(unsigned))
        ))
        ContactRepository.validateCard(card)
        assertThrows(IllegalStateException::class.java) {
            ContactRepository.validateCard(card.copy(signingKey = Encoding.base64Url(VeilCrypto.randomBytes(32))))
        }
        assertThrows(IllegalStateException::class.java) {
            ContactRepository.validateCard(card.copy(onionAddress = "b".repeat(56) + ".onion"))
        }
    }

    @Test
    fun userIdBindsSignalIdentity() {
        val identity = IdentityKeyPair.generate()
        val id = Encoding.userId(identity.publicKey.serialize())
        assertEquals(id, Encoding.userId(identity.publicKey.serialize()))
        assertTrue(id.matches(Regex("[A-Za-z0-9_-]{43}")))
    }
}
