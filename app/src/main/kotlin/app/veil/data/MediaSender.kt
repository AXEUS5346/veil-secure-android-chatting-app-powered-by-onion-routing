package app.veil.data

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.veil.crypto.MediaCrypto
import app.veil.crypto.VeilCrypto
import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import app.veil.protocol.MediaMetaPayload
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

class MediaSender(
    private val context: Context,
    private val repository: MediaRepository,
    private val directory: File
) {
    fun prepare(uri: Uri, conversationId: String, caption: String, senderId: String): PreparedMedia {
        val resolver = context.contentResolver
        val declaredMime = resolver.getType(uri)?.lowercase() ?: throw IllegalArgumentException("Unknown media type")
        require(declaredMime in MediaRepository.SUPPORTED_MIME_TYPES) { "Unsupported media type" }
        val size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            ?: throw IllegalArgumentException("Cannot read media")
        require(size in 1..Limits.MAX_MEDIA_BYTES) { "Media is too large" }
        if (declaredMime.startsWith("image/")) require(size <= Limits.MAX_IMAGE_BYTES) { "Image is too large" }

        val sniffed = resolver.openInputStream(uri)?.use { input ->
            val header = ByteArray(16)
            val read = input.read(header)
            header.copyOf(read.coerceAtLeast(0))
        } ?: throw IllegalArgumentException("Cannot read media")
        val mime = sniffMime(sniffed) ?: throw IllegalArgumentException("Media content does not match a supported type")
        require(mime == declaredMime || (declaredMime == "video/quicktime" && mime == "video/mp4") ||
            (declaredMime == "image/jpg" && mime == "image/jpeg")) { "Media MIME mismatch" }

        val dimensions = if (mime.startsWith("image/")) imageDimensions(uri) else videoDimensions(uri, mime)
        if (mime.startsWith("image/")) {
            require(dimensions.first in 1..Limits.MAX_IMAGE_DIMENSION && dimensions.second in 1..Limits.MAX_IMAGE_DIMENSION)
            require(dimensions.first.toLong() * dimensions.second <= Limits.MAX_IMAGE_PIXELS) { "Image resolution is too large" }
        }

        val attachmentId = AttachmentRecord.newId()
        val key = VeilCrypto.randomBytes(32)
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        resolver.openInputStream(uri)?.use { input ->
            while (true) {
                val chunk = input.readUpTo(Limits.MEDIA_CHUNK_BYTES) ?: break
                total += chunk.size
                require(total <= size)
                digest.update(chunk)
            }
        } ?: throw IllegalArgumentException("Cannot read media")
        require(total == size)

        val meta = MediaMetaPayload(
            attachmentId = attachmentId,
            conversationId = conversationId,
            mimeType = mime,
            size = size,
            sha256 = Encoding.base64Url(digest.digest()),
            mediaKey = Encoding.base64Url(key),
            width = dimensions.first,
            height = dimensions.second,
            durationMillis = if (mime.startsWith("video/")) dimensions.third else 0L,
            caption = caption
        )
        val record = repository.createOutgoing(meta, key, senderId)
        val file = File(directory, record.fileName)
        try {
            RandomAccessFile(file, "rw").use { access ->
                access.setLength(MediaCrypto.HEADER_SIZE)
                var index = 0
                resolver.openInputStream(uri)?.use { input ->
                    while (true) {
                        val plaintext = input.readUpTo(Limits.MEDIA_CHUNK_BYTES) ?: break
                        val encrypted = MediaCrypto.encryptChunk(plaintext, key, attachmentId, index, Encoding.decodeBase64Url(meta.sha256))
                        access.writeInt(index)
                        access.write(encrypted)
                        index++
                    }
                } ?: throw IllegalArgumentException("Cannot read media")
                MediaCrypto.patchHeader(access, Limits.MEDIA_CHUNK_BYTES, size, Encoding.decodeBase64Url(meta.sha256))
                access.fd.sync()
            }
            repository.markOutgoingReady(attachmentId)
            return PreparedMedia(meta, file, record)
        } catch (error: Exception) {
            file.delete()
            repository.delete(attachmentId)
            throw error
        }
    }

    private fun imageDimensions(uri: Uri): Triple<Int, Int, Long> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalArgumentException("Cannot decode image")
        require(options.outWidth > 0 && options.outHeight > 0) { "Invalid image dimensions" }
        return Triple(options.outWidth, options.outHeight, 0L)
    }

    private fun videoDimensions(uri: Uri, mime: String): Triple<Int, Int, Long> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            require(duration in 1..Limits.MAX_MEDIA_DURATION_MILLIS) { "Video is too long" }
            Triple(width, height, duration)
        } finally {
            retriever.release()
        }
    }

    private fun sniffMime(header: ByteArray): String? = when {
        header.size >= 3 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() && header[2] == 0xff.toByte() -> "image/jpeg"
        header.size >= 8 && String(header, 0, 8, Charsets.US_ASCII) == "\u0089PNG\r\n\u001a\n" -> "image/png"
        header.size >= 6 && String(header, 0, 6, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a") -> "image/gif"
        header.size >= 12 && String(header, 0, 4, Charsets.US_ASCII) == "RIFF" && String(header, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        header.size >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp" -> "video/mp4"
        header.size >= 4 && header[0] == 0x1a.toByte() && header[1] == 0x45.toByte() && header[2] == 0xdf.toByte() && header[3] == 0xa3.toByte() -> "video/webm"
        else -> null
    }

    private fun InputStream.readUpTo(limit: Int): ByteArray? {
        val buffer = ByteArray(limit)
        var count = 0
        while (count < limit) {
            val read = read(buffer, count, limit - count)
            if (read < 0) return if (count == 0) null else buffer.copyOf(count)
            if (read > 0) count += read
        }
        return buffer
    }

    data class PreparedMedia(val meta: MediaMetaPayload, val encryptedFile: File, val record: AttachmentRecord)
}
