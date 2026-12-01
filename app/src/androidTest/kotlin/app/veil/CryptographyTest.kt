package app.veil

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.veil.crypto.MediaCrypto
import app.veil.crypto.VeilCrypto
import app.veil.protocol.Encoding
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CryptographyTest {
    @Test
    fun ed25519SignsAndRejectsTampering() {
        val (public, secret) = VeilCrypto.signingKeyPair()
        val message = "authenticated message".toByteArray()
        val signature = VeilCrypto.sign(message, secret)
        assertTrue(VeilCrypto.verify(message, signature, public))
        assertFalse(VeilCrypto.verify("tampered message".toByteArray(), signature, public))
        val damaged = signature.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(VeilCrypto.verify(message, damaged, public))
    }

    @Test
    fun torClientAuthKeysAreValidX25519() {
        val (public, secret) = VeilCrypto.torClientAuthKeyPair()
        val content = VeilCrypto.torAuthFileContent("a".repeat(56) + ".onion", secret)
        assertTrue(content.endsWith("\n"))
        assertTrue(content.contains(":descriptor:x25519:${Encoding.base32(secret)}"))
        assertFalse(content.contains(Encoding.base32(public)))
    }

    @Test
    fun mediaChunksRoundTripAndBindContext() {
        val attachmentId = UUID.randomUUID().toString()
        val key = VeilCrypto.randomBytes(32)
        val digest = Encoding.sha256("media digest")
        val plaintext = VeilCrypto.randomBytes(48 * 1024)
        val encrypted = MediaCrypto.encryptChunk(plaintext, key, attachmentId, 3, digest)
        assertArrayEquals(
            plaintext,
            MediaCrypto.decryptChunk(encrypted, key, attachmentId, 3, digest)
        )
        assertThrows {
            MediaCrypto.decryptChunk(encrypted, key, attachmentId, 4, digest)
        }
        val tampered = encrypted.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        assertThrows { MediaCrypto.decryptChunk(tampered, key, attachmentId, 3, digest) }
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected authentication failure")
        } catch (_: Exception) {
        }
    }
}
