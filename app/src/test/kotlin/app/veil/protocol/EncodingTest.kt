package app.veil.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EncodingTest {
    @Test
    fun `base32 round trips canonical values`() {
        listOf(byteArrayOf(0), byteArrayOf(-1), ByteArray(32) { it.toByte() }).forEach { value ->
            assertArrayEquals(value, Encoding.decodeBase32(Encoding.base32(value)))
        }
    }

    @Test
    fun `base32 rejects non canonical padding and invalid symbols`() {
        assertThrows { Encoding.decodeBase32("MZ") }
        assertThrows { Encoding.decodeBase32("MZXW6===") }
        assertThrows { Encoding.decodeBase32("0") }
    }

    @Test
    fun `user id derives from identity and validates length`() {
        val id = Encoding.userId(ByteArray(33) { 5 })
        assertTrue(Limits.validUserId(id))
        assertFalse(Limits.validUserId(id.dropLast(1)))
        assertFalse(Limits.validUserId("not-a-user-id"))
    }

    @Test
    fun `full media chunk base64 round trips`() {
        val value = ByteArray(49_192) { (it * 7).toByte() }
        val encoded = Encoding.base64Url(value)
        assertTrue(encoded.length > 65_000)
        assertArrayEquals(value, Encoding.decodeBase64Url(encoded))
    }

    @Test
    fun `constant time comparison handles different lengths`() {
        assertTrue(Encoding.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2)))
        assertFalse(Encoding.constantTimeEquals(byteArrayOf(1), byteArrayOf(1, 2)))
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected exception")
        } catch (_: IllegalArgumentException) {
        }
    }
}
