package app.veil.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException

class WireFrameTest {
    @Test
    fun `frame round trip`() {
        val sender = ByteArray(32) { it.toByte() }
        val ciphertext = ByteArray(100) { (it * 3).toByte() }
        val encoded = WireFrame.encode(WireFrame.SIGNAL, sender, ciphertext)
        val decoded = WireFrame.decode(DataInputStream(ByteArrayInputStream(encoded)))
        assertEquals(WireFrame.SIGNAL, decoded.kind)
        assertArrayEquals(sender, decoded.senderId)
        assertArrayEquals(ciphertext, decoded.ciphertext)
    }

    @Test
    fun `truncated frame is rejected`() {
        val encoded = WireFrame.encode(WireFrame.PREKEY, ByteArray(32), byteArrayOf(1))
        assertThrows(EOFException::class.java) {
            WireFrame.decode(DataInputStream(ByteArrayInputStream(encoded.copyOf(encoded.size - 1))))
        }
    }

    @Test
    fun `magic and oversized length are rejected`() {
        val encoded = WireFrame.encode(WireFrame.SIGNAL, ByteArray(32), byteArrayOf(1))
        encoded[0] = 'X'.code.toByte()
        assertThrows(IOException::class.java) { WireFrame.decode(DataInputStream(ByteArrayInputStream(encoded))) }

        val oversized = WireFrame.encode(WireFrame.SIGNAL, ByteArray(32), byteArrayOf(1)).also {
            it[5] = 0x7f; it[6] = 0xff.toByte(); it[7] = 0xff.toByte(); it[8] = 0xff.toByte()
        }
        assertThrows(IOException::class.java) { WireFrame.decode(DataInputStream(ByteArrayInputStream(oversized))) }
    }
}
