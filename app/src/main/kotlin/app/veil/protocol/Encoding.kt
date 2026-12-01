package app.veil.protocol

import java.security.MessageDigest
import java.util.Base64

object Encoding {
    private val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray()

    fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun decodeBase64Url(value: String): ByteArray {
        require(value.length <= Limits.MAX_FRAME_BYTES) { "Encoded value is too large" }
        return Base64.getUrlDecoder().decode(value)
    }

    fun base32(bytes: ByteArray): String {
        var accumulator = 0
        var bits = 0
        val output = StringBuilder((bytes.size * 8 + 4) / 5)
        for (byte in bytes) {
            accumulator = (accumulator shl 8) or (byte.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                output.append(alphabet[(accumulator ushr bits) and 31])
            }
        }
        if (bits > 0) output.append(alphabet[(accumulator shl (5 - bits)) and 31])
        return output.toString()
    }

    fun decodeBase32(value: String): ByteArray {
        require(value.length in 1..16_384 && value.all { it.uppercaseChar() in alphabet }) {
            "Invalid base32 value"
        }
        val canonical = value.uppercase()
        require(canonical.length % 8 in setOf(0, 2, 4, 5, 7)) { "Invalid base32 length" }
        var accumulator = 0
        var bits = 0
        val output = ByteArray(value.length * 5 / 8)
        var index = 0
        for (character in value) {
            accumulator = (accumulator shl 5) or alphabet.indexOf(character.uppercaseChar())
            bits += 5
            if (bits >= 8) {
                bits -= 8
                output[index++] = ((accumulator ushr bits) and 0xff).toByte()
            }
        }
        require(accumulator and ((1 shl bits) - 1) == 0) { "Non-canonical base32 value" }
        return output.copyOf(index)
    }

    fun sha256(value: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(value)

    fun sha256(value: String): ByteArray = sha256(value.toByteArray(Charsets.UTF_8))

    fun userId(identityPublicKey: ByteArray): String =
        base64Url(sha256("veil-user-id-v1\u0000".toByteArray() + identityPublicKey))

    fun constantTimeEquals(first: ByteArray, second: ByteArray): Boolean =
        MessageDigest.isEqual(first, second)
}
