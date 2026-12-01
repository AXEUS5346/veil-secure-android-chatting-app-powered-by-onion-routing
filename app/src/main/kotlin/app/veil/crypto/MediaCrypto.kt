package app.veil.crypto

import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.AEAD
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile
import java.util.UUID

object MediaCrypto {
    private const val MAGIC = "VEILMED1"
    private const val VERSION = 1
    private val sodium = LazySodiumAndroid(SodiumAndroid())

    fun associatedData(attachmentId: String, index: Int, digest: ByteArray): ByteArray {
        val uuid = UUID.fromString(attachmentId)
        val id = ByteArray(16).also {
            java.nio.ByteBuffer.wrap(it).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits)
        }
        return byteArrayOf(VERSION.toByte()) + id + ByteArray(4).also {
            java.nio.ByteBuffer.wrap(it).putInt(index)
        } + digest
    }

    fun encryptChunk(
        plaintext: ByteArray,
        key: ByteArray,
        attachmentId: String,
        index: Int,
        digest: ByteArray
    ): ByteArray {
        require(key.size == AEAD.XCHACHA20POLY1305_IETF_KEYBYTES)
        require(plaintext.size <= 64 * 1024)
        val nonce = VeilCrypto.randomBytes(AEAD.XCHACHA20POLY1305_IETF_NPUBBYTES)
        val ciphertext = ByteArray(plaintext.size + AEAD.XCHACHA20POLY1305_IETF_ABYTES)
        val aad = associatedData(attachmentId, index, digest)
        check(sodium.cryptoAeadXChaCha20Poly1305IetfEncrypt(
            ciphertext, null, plaintext, plaintext.size.toLong(), aad, aad.size.toLong(), null, nonce, key
        )) { "Media encryption failed" }
        return nonce + ciphertext
    }

    fun decryptChunk(
        encrypted: ByteArray,
        key: ByteArray,
        attachmentId: String,
        index: Int,
        digest: ByteArray
    ): ByteArray {
        require(key.size == AEAD.XCHACHA20POLY1305_IETF_KEYBYTES)
        require(encrypted.size in 40..64 * 1024 + 16)
        val nonce = encrypted.copyOfRange(0, 24)
        val ciphertext = encrypted.copyOfRange(24, encrypted.size)
        val plaintext = ByteArray(ciphertext.size - AEAD.XCHACHA20POLY1305_IETF_ABYTES)
        val aad = associatedData(attachmentId, index, digest)
        check(sodium.cryptoAeadXChaCha20Poly1305IetfDecrypt(
            plaintext, null, null, ciphertext, ciphertext.size.toLong(), aad, aad.size.toLong(), nonce, key
        )) { "Media authentication failed" }
        return plaintext
    }

    fun writeHeader(output: DataOutputStream, chunkSize: Int, totalSize: Long, digest: ByteArray) {
        require(chunkSize in 1..64 * 1024 && digest.size == 32)
        output.write(MAGIC.toByteArray(Charsets.US_ASCII))
        output.writeByte(VERSION)
        output.writeInt(chunkSize)
        output.writeLong(totalSize)
        output.write(digest)
    }

    fun writeRecord(output: DataOutputStream, index: Int, encrypted: ByteArray) {
        require(index >= 0 && encrypted.size in 40..64 * 1024 + 16)
        output.writeInt(index)
        output.write(encrypted)
    }

    fun readRecord(input: DataInputStream, expectedIndex: Int, key: ByteArray, attachmentId: String, digest: ByteArray): ByteArray {
        val index = input.readInt()
        check(index == expectedIndex) { "Out-of-order media chunk" }
        val length = input.readInt()
        require(length in 40..64 * 1024 + 16)
        val encrypted = ByteArray(length)
        input.readFully(encrypted)
        return decryptChunk(encrypted, key, attachmentId, index, digest)
    }

    fun verifyDigest(plaintextHash: ByteArray, expectedDigest: ByteArray) {
        check(Encoding.constantTimeEquals(plaintextHash, expectedDigest)) { "Media digest mismatch" }
    }

    fun patchHeader(file: RandomAccessFile, chunkSize: Int, totalSize: Long, digest: ByteArray) {
        file.seek(0)
        file.write(MAGIC.toByteArray(Charsets.US_ASCII))
        file.writeByte(VERSION)
        file.writeInt(chunkSize)
        file.writeLong(totalSize)
        file.write(digest)
    }

    fun readHeader(file: RandomAccessFile): Header {
        file.seek(0)
        val magic = ByteArray(8)
        file.readFully(magic)
        check(String(magic, Charsets.US_ASCII) == MAGIC)
        check(file.readByte().toInt() == VERSION)
        val chunkSize = file.readInt()
        val totalSize = file.readLong()
        require(chunkSize in 1..64 * 1024 && totalSize in 1..Limits.MAX_MEDIA_BYTES)
        val digest = ByteArray(32)
        file.readFully(digest)
        return Header(chunkSize, totalSize, digest)
    }

    fun recordOffset(headerSize: Long, chunkSize: Int, index: Int): Long =
        headerSize + index.toLong() * (4L + 24 + chunkSize + 16)

    data class Header(val chunkSize: Int, val totalSize: Long, val digest: ByteArray) {
        val size: Long get() = HEADER_SIZE
    }

    const val HEADER_SIZE = 53L
}
