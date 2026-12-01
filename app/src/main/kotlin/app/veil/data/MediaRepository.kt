package app.veil.data

import android.content.ContentValues
import app.veil.crypto.MediaCrypto
import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import app.veil.protocol.MediaMetaPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

class MediaRepository(
    private val database: VeilDatabase,
    private val directory: File
) {
    private val state = MutableStateFlow<List<AttachmentRecord>>(emptyList())
    val attachments: StateFlow<List<AttachmentRecord>> = state.asStateFlow()
    private val reactionState = MutableStateFlow<List<ReactionRecord>>(emptyList())
    val reactions: StateFlow<List<ReactionRecord>> = reactionState.asStateFlow()

    init {
        directory.mkdirs()
        refresh()
    }

    @Synchronized
    fun createOutgoing(meta: MediaMetaPayload, key: ByteArray, senderId: String): AttachmentRecord {
        validateMeta(meta)
        require(Limits.validUserId(senderId))
        ensureStorageAllowance(meta.size, senderId, null)
        val record = AttachmentRecord(
            meta.attachmentId, meta.conversationId, senderId, meta.mimeType, meta.size,
            meta.sha256, key, fileFor(meta.attachmentId).name, meta.width, meta.height,
            meta.durationMillis, AttachmentRecord.RECEIVING, 0, System.currentTimeMillis()
        )
        persist(record)
        return record
    }

    @Synchronized
    fun beginIncoming(meta: MediaMetaPayload, senderId: String): BeginResult {
        validateMeta(meta)
        require(Limits.validUserId(senderId))
        ensureStorageAllowance(meta.size, senderId, meta.attachmentId)
        val key = Encoding.decodeBase64Url(meta.mediaKey)
        val existing = get(meta.attachmentId)
        if (existing != null) {
            require(existing.senderId == senderId) { "Attachment sender mismatch" }
            require(
                existing.conversationId == meta.conversationId && existing.mimeType == meta.mimeType &&
                    existing.size == meta.size && existing.sha256 == meta.sha256 &&
                    existing.mediaKey.contentEquals(key) && existing.width == meta.width &&
                    existing.height == meta.height && existing.durationMillis == meta.durationMillis
            ) { "Attachment identity mismatch" }
            return BeginResult(existing, existing.status == AttachmentRecord.READY)
        }
        val record = AttachmentRecord(
            meta.attachmentId, meta.conversationId, senderId, meta.mimeType, meta.size,
            meta.sha256, key, fileFor(meta.attachmentId).name, meta.width, meta.height,
            meta.durationMillis, AttachmentRecord.RECEIVING, 0, System.currentTimeMillis()
        )
        val file = fileFor(meta.attachmentId)
        RandomAccessFile(file, "rw").use { it.setLength(53L) }
        persist(record)
        return BeginResult(record, false)
    }

    @Synchronized
    fun appendChunk(attachmentId: String, senderId: String, index: Int, encryptedChunk: ByteArray): Boolean {
        val record = get(attachmentId) ?: return false
        if (record.senderId != senderId) return false
        if (record.status != AttachmentRecord.RECEIVING || index != record.receivedChunks) return false
        val expectedSize = if (index == record.receivedChunks) {
            minOf(Limits.MEDIA_CHUNK_BYTES.toLong(), record.size - index.toLong() * Limits.MEDIA_CHUNK_BYTES).toInt()
        } else return false
        if (encryptedChunk.size != expectedSize + 40) return false
        MediaCrypto.decryptChunk(
            encryptedChunk, record.mediaKey, attachmentId, index, Encoding.decodeBase64Url(record.sha256)
        )
        val file = fileFor(attachmentId)
        RandomAccessFile(file, "rw").use { access ->
            access.seek(access.length())
            access.writeInt(index)
            access.write(encryptedChunk)
            access.fd.sync()
        }
        val updated = record.copy(receivedChunks = index + 1)
        persist(updated)
        return true
    }

    @Synchronized
    fun complete(attachmentId: String): Boolean {
        val record = get(attachmentId) ?: return false
        if (record.status == AttachmentRecord.READY) return true
        if (record.status != AttachmentRecord.RECEIVING) return false
        val expectedChunks = ((record.size + Limits.MEDIA_CHUNK_BYTES - 1) / Limits.MEDIA_CHUNK_BYTES).toInt()
        if (record.receivedChunks != expectedChunks) return false
        val file = fileFor(attachmentId)
        return try {
            RandomAccessFile(file, "rw").use { access ->
                MediaCrypto.patchHeader(access, Limits.MEDIA_CHUNK_BYTES, record.size, Encoding.decodeBase64Url(record.sha256))
                access.fd.sync()
            }
            verify(file, record)
            persist(record.copy(status = AttachmentRecord.READY))
            true
        } catch (_: Exception) {
            file.delete()
            persist(record.copy(status = AttachmentRecord.FAILED))
            false
        }
    }

    fun markOutgoingReady(attachmentId: String) {
        val record = get(attachmentId) ?: return
        val chunks = ((record.size + Limits.MEDIA_CHUNK_BYTES - 1) / Limits.MEDIA_CHUNK_BYTES).toInt()
        persist(record.copy(status = AttachmentRecord.READY, receivedChunks = chunks))
    }

    fun markFailed(attachmentId: String) {
        get(attachmentId)?.let {
            fileFor(attachmentId).delete()
            persist(it.copy(status = AttachmentRecord.FAILED))
        }
    }

    fun attachToMessage(messageId: String, attachmentId: String) {
        database.write { db ->
            db.insertOrThrow("message_attachments", null, ContentValues().apply {
                put("message_id", messageId); put("attachment_id", attachmentId)
            })
        }
    }

    fun attachmentForMessage(messageId: String): AttachmentRecord? = database.read { db ->
        db.rawQuery(
            "SELECT a.* FROM attachments a JOIN message_attachments ma ON ma.attachment_id=a.id WHERE ma.message_id=?",
            arrayOf(messageId)
        ).use { if (it.moveToFirst()) it.attachment() else null }
    }

    fun open(attachmentId: String): OpenedMedia? {
        val record = get(attachmentId) ?: return null
        if (record.status != AttachmentRecord.READY) return null
        val file = fileFor(attachmentId)
        if (!file.isFile) return null
        return OpenedMedia(record, file)
    }

    fun decryptImage(attachmentId: String): ByteArray? {
        val opened = open(attachmentId) ?: return null
        if (!opened.record.mimeType.startsWith("image/")) return null
        if (opened.record.size > Limits.MAX_IMAGE_BYTES) return null
        val bytes = decryptAll(opened)
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(options.outWidth in 1..Limits.MAX_IMAGE_DIMENSION && options.outHeight in 1..Limits.MAX_IMAGE_DIMENSION)
        require(options.outWidth.toLong() * options.outHeight <= Limits.MAX_IMAGE_PIXELS)
        return bytes
    }

    fun delete(attachmentId: String) {
        get(attachmentId)?.let { fileFor(attachmentId).delete() }
        database.write { it.delete("attachments", "id=?", arrayOf(attachmentId)) }
        refresh()
    }

    fun addReaction(messageId: String, senderId: String, emoji: String) {
        validateEmoji(emoji)
        database.write { db ->
            db.insertWithOnConflict("reactions", null, ContentValues().apply {
                put("message_id", messageId); put("sender_id", senderId); put("emoji", emoji)
                put("created_at", System.currentTimeMillis())
            }, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        }
        refreshReactions()
    }

    fun removeReaction(messageId: String, senderId: String, emoji: String) {
        database.write {
            it.delete("reactions", "message_id=? AND sender_id=? AND emoji=?", arrayOf(messageId, senderId, emoji))
        }
        refreshReactions()
    }

    fun get(id: String): AttachmentRecord? = state.value.firstOrNull { it.id == id }

    fun cleanupStaleTransfers() {
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
        val stale = database.read { db ->
            db.rawQuery(
                "SELECT id FROM attachments WHERE status=? AND created_at<?",
                arrayOf(AttachmentRecord.RECEIVING, cutoff.toString())
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        }
        stale.forEach(::delete)
    }

    fun refresh() {
        state.value = database.read { db ->
            db.rawQuery("SELECT * FROM attachments ORDER BY created_at", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.attachment()) }
            }
        }
        refreshReactions()
    }

    private fun persist(record: AttachmentRecord) {
        database.write { db ->
            db.replace("attachments", null, ContentValues().apply {
                put("id", record.id); put("conversation_id", record.conversationId)
                put("sender_id", record.senderId)
                put("mime_type", record.mimeType); put("size", record.size); put("sha256", record.sha256)
                put("media_key", record.mediaKey); put("file_name", record.fileName)
                put("width", record.width); put("height", record.height); put("duration_millis", record.durationMillis)
                put("status", record.status); put("received_chunks", record.receivedChunks); put("created_at", record.createdAt)
            })
        }
        refresh()
    }

    private fun verify(file: File, record: AttachmentRecord) {
        val key = record.mediaKey
        val digest = Encoding.decodeBase64Url(record.sha256)
        val actual = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { access ->
            val header = MediaCrypto.readHeader(access)
            check(header.totalSize == record.size && header.digest.contentEquals(digest))
            var index = 0
            var remaining = record.size
            while (remaining > 0) {
                val length = access.readInt()
                require(length in 40..Limits.MEDIA_CHUNK_BYTES + 40)
                val encrypted = ByteArray(length)
                access.readFully(encrypted)
                val plaintext = MediaCrypto.decryptChunk(encrypted, key, record.id, index, digest)
                check(plaintext.size == minOf(Limits.MEDIA_CHUNK_BYTES.toLong(), remaining).toInt())
                actual.update(plaintext)
                remaining -= plaintext.size
                index++
            }
            check(access.filePointer == access.length())
        }
        MediaCrypto.verifyDigest(actual.digest(), digest)
    }

    private fun decryptAll(opened: OpenedMedia): ByteArray {
        val output = java.io.ByteArrayOutputStream(opened.record.size.toInt())
        RandomAccessFile(opened.file, "r").use { access ->
            val header = MediaCrypto.readHeader(access)
            var index = 0
            var remaining = header.totalSize
            while (remaining > 0) {
                val length = access.readInt()
                require(length in 40..Limits.MEDIA_CHUNK_BYTES + 40)
                val encrypted = ByteArray(length)
                access.readFully(encrypted)
                val plaintext = MediaCrypto.decryptChunk(encrypted, opened.record.mediaKey, opened.record.id, index, header.digest)
                output.write(plaintext)
                remaining -= plaintext.size
                index++
            }
        }
        return output.toByteArray()
    }

    private fun refreshReactions() {
        reactionState.value = database.read { db ->
            db.rawQuery("SELECT * FROM reactions ORDER BY created_at", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(ReactionRecord(
                        cursor.string("message_id"), cursor.string("sender_id"), cursor.string("emoji"), cursor.long("created_at")
                    ))
                }
            }
        }
    }

    private fun fileFor(id: String): File {
        UUID.fromString(id)
        return File(directory, "$id.veilmedia")
    }

    private fun ensureStorageAllowance(size: Long, senderId: String, excludingId: String?) {
        val exclusion = if (excludingId == null) "" else " AND id<>?"
        val args = if (excludingId == null) arrayOf(senderId) else arrayOf(senderId, excludingId)
        val pending = database.read { db ->
            db.rawQuery(
                "SELECT COUNT(*), COALESCE(SUM(size),0) FROM attachments WHERE status=? AND sender_id=?$exclusion",
                arrayOf(AttachmentRecord.RECEIVING, *args)
            ).use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        }
        require(pending.first < MAX_PENDING_PER_SENDER) { "Too many pending attachments" }
        require(pending.second + size <= MAX_PENDING_BYTES_PER_SENDER) { "Pending attachment limit reached" }

        val pendingTotal = database.read { db ->
            db.rawQuery(
                "SELECT COUNT(*), COALESCE(SUM(size),0) FROM attachments WHERE status=? AND id<>?",
                arrayOf(AttachmentRecord.RECEIVING, excludingId ?: "")
            ).use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        }
        require(pendingTotal.first < MAX_PENDING_ATTACHMENTS_TOTAL) { "Too many pending attachments" }
        require(pendingTotal.second + size <= MAX_PENDING_BYTES_TOTAL) { "Pending media limit reached" }

        val used = database.read { db ->
            db.rawQuery(
                "SELECT COALESCE(SUM(CASE WHEN status='ready' THEN size ELSE received_chunks*? END),0) FROM attachments WHERE id<>? AND status<>'failed'",
                arrayOf(Limits.MEDIA_CHUNK_BYTES.toString(), excludingId ?: "")
            ).use { it.moveToFirst(); it.getLong(0) }
        }
        require(used + size <= MAX_STORED_MEDIA_BYTES) { "Encrypted media storage limit reached" }
    }

    private fun validateMeta(meta: MediaMetaPayload) {
        UUID.fromString(meta.attachmentId)
        require(meta.conversationId.length in 1..128)
        require(meta.mimeType in SUPPORTED_MIME_TYPES)
        require(meta.size in 1..Limits.MAX_MEDIA_BYTES)
        if (meta.mimeType.startsWith("image/")) {
            require(meta.size <= Limits.MAX_IMAGE_BYTES)
            require(meta.width in 1..Limits.MAX_IMAGE_DIMENSION && meta.height in 1..Limits.MAX_IMAGE_DIMENSION)
            require(meta.width.toLong() * meta.height <= Limits.MAX_IMAGE_PIXELS)
        }
        require(Encoding.decodeBase64Url(meta.sha256).size == 32)
        require(Encoding.decodeBase64Url(meta.mediaKey).size == 32)
        require(meta.width in 0..Limits.MAX_IMAGE_DIMENSION && meta.height in 0..Limits.MAX_IMAGE_DIMENSION)
        require(meta.durationMillis in 0..Limits.MAX_MEDIA_DURATION_MILLIS)
        require(meta.caption.toByteArray(Charsets.UTF_8).size <= Limits.MAX_MESSAGE_BYTES)
    }

    data class BeginResult(val attachment: AttachmentRecord, val alreadyComplete: Boolean)
    data class OpenedMedia(val record: AttachmentRecord, val file: File)

    companion object {
        const val MAX_STORED_MEDIA_BYTES = 256L * 1024 * 1024
        const val MAX_PENDING_PER_SENDER = 2
        const val MAX_PENDING_BYTES_PER_SENDER = 50L * 1024 * 1024
        const val MAX_PENDING_ATTACHMENTS_TOTAL = 16
        const val MAX_PENDING_BYTES_TOTAL = 100L * 1024 * 1024
        val SUPPORTED_MIME_TYPES = setOf(
            "image/jpeg", "image/png", "image/webp", "image/gif",
            "video/mp4", "video/webm", "video/3gpp", "video/quicktime"
        )

        fun validateEmoji(emoji: String) {
            require(emoji.isNotBlank() && emoji.toByteArray(Charsets.UTF_8).size <= 32)
            require(emoji.codePoints().allMatch { cp ->
                cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp == 0xFE0F || cp == 0x200D || cp in 0x1F3FB..0x1F3FF
            })
        }
    }
}

private fun android.database.Cursor.attachment(): AttachmentRecord = AttachmentRecord(
    string("id"), string("conversation_id"), string("sender_id"), string("mime_type"), long("size"), string("sha256"),
    blob("media_key"), string("file_name"), int("width"), int("height"), long("duration_millis"),
    string("status"), int("received_chunks"), long("created_at")
)
