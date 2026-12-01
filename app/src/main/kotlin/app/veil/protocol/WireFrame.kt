package app.veil.protocol

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

object WireFrame {
    private val magic = "VEIL1".toByteArray(Charsets.US_ASCII)
    const val PREKEY = 1
    const val SIGNAL = 2

    fun encode(kind: Int, senderId: ByteArray, ciphertext: ByteArray): ByteArray {
        require(kind == PREKEY || kind == SIGNAL) { "Unsupported frame type" }
        require(senderId.size == 32) { "Invalid sender identifier" }
        require(ciphertext.size in 1..Limits.MAX_FRAME_BYTES - 42) { "Invalid ciphertext size" }
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            stream.write(magic)
            stream.writeInt(1 + senderId.size + ciphertext.size)
            stream.writeByte(kind)
            stream.write(senderId)
            stream.write(ciphertext)
        }
        return output.toByteArray()
    }

    fun decode(input: DataInputStream): Decoded {
        val header = ByteArray(9)
        try {
            input.readFully(header)
        } catch (_: EOFException) {
            throw EOFException("Connection closed")
        }
        if (!header.copyOfRange(0, 5).contentEquals(magic)) throw IOException("Invalid frame magic")
        val length = ByteBuffer.wrap(header, 5, 4).int
        if (length !in 34..Limits.MAX_FRAME_BYTES - 9) throw IOException("Invalid frame length")
        val body = ByteArray(length)
        input.readFully(body)
        val kind = body[0].toInt() and 0xff
        if (kind != PREKEY && kind != SIGNAL) throw IOException("Unsupported frame type")
        return Decoded(kind, body.copyOfRange(1, 33), body.copyOfRange(33, body.size))
    }

    data class Decoded(val kind: Int, val senderId: ByteArray, val ciphertext: ByteArray)
}
