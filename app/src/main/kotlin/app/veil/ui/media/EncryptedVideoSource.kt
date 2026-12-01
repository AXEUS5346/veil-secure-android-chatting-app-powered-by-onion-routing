package app.veil.ui.media

import app.veil.crypto.MediaCrypto
import app.veil.data.AttachmentRecord
import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import android.media.MediaDataSource
import java.io.RandomAccessFile

class EncryptedVideoSource(record: AttachmentRecord, filePath: String) : MediaDataSource() {
    private val access = RandomAccessFile(filePath, "r")
    private val header = MediaCrypto.readHeader(access)
    private val key = record.mediaKey
    private val attachmentId = record.id
    private val digest = Encoding.decodeBase64Url(record.sha256)

    init {
        require(header.totalSize == record.size && header.digest.contentEquals(digest))
    }

    override fun getSize(): Long = header.totalSize

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || offset < 0 || size < 0 || offset > buffer.size || size > buffer.size - offset) {
            throw IllegalArgumentException("Invalid read bounds")
        }
        if (position >= header.totalSize || size == 0) return 0
        val count = minOf(size.toLong(), header.totalSize - position).toInt()
        var written = 0
        while (written < count) {
            val absolute = position + written
            val index = (absolute / header.chunkSize).toInt()
            val within = (absolute % header.chunkSize).toInt()
            val chunk = readChunk(index)
            val available = minOf(count - written, chunk.size - within)
            if (available <= 0) throw IllegalStateException("Corrupt media chunk")
            chunk.copyInto(buffer, offset + written, within, within + available)
            written += available
        }
        return count
    }

    override fun close() {
        access.close()
    }

    private fun readChunk(index: Int): ByteArray {
        val remaining = header.totalSize - index.toLong() * header.chunkSize
        val expected = minOf(header.chunkSize.toLong(), remaining).toInt()
        access.seek(MediaCrypto.recordOffset(header.size, header.chunkSize, index))
        val storedIndex = access.readInt()
        require(storedIndex == index)
        val length = access.readInt()
        require(length == expected + 40 && length <= Limits.MEDIA_CHUNK_BYTES + 40)
        val encrypted = ByteArray(length)
        access.readFully(encrypted)
        return MediaCrypto.decryptChunk(encrypted, key, attachmentId, index, digest).also {
            require(it.size == expected)
        }
    }
}
