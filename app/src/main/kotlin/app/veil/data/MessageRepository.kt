package app.veil.data

import android.content.ContentValues
import app.veil.protocol.Limits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

class MessageRepository(private val database: VeilDatabase) {
    private val conversationState = MutableStateFlow<List<ConversationRecord>>(emptyList())
    private val messageStates = mutableMapOf<String, MutableStateFlow<List<MessageRecord>>>()

    val conversations: StateFlow<List<ConversationRecord>> = conversationState.asStateFlow()

    init {
        refreshConversations()
    }

    fun messages(conversationId: String): StateFlow<List<MessageRecord>> = synchronized(messageStates) {
        messageStates.getOrPut(conversationId) { MutableStateFlow(loadMessages(conversationId)) }
    }.asStateFlow()

    fun ensureDirectConversation(contact: ContactRecord) {
        database.write { db ->
            val values = ContentValues().apply {
                put("id", ConversationRecord.directId(contact.userId))
                put("type", ConversationRecord.DIRECT)
                put("title", contact.displayName)
                put("updated_at", System.currentTimeMillis())
                put("archived", 0)
            }
            db.insertWithOnConflict("conversations", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        }
        refreshConversations()
    }

    fun ensureGroupConversation(groupId: String, name: String) {
        database.write { db ->
            val values = ContentValues().apply {
                put("id", groupId)
                put("type", ConversationRecord.GROUP)
                put("title", name)
                put("updated_at", System.currentTimeMillis())
                put("archived", 0)
            }
            db.insertWithOnConflict("conversations", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        }
        refreshConversations()
    }

    fun nextOutgoingCounter(senderId: String, scope: String): Long = database.transaction { db ->
        val (lastSent, lastReceived) = db.rawQuery(
            "SELECT last_sent, last_received FROM counters WHERE sender_id=? AND scope=?",
            arrayOf(senderId, scope)
        ).use {
            if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else 0L to 0L
        }
        val next = lastSent + 1
        db.replace("counters", null, ContentValues().apply {
            put("sender_id", senderId); put("scope", scope)
            put("last_sent", next); put("last_received", lastReceived)
        })
        next
    }

    fun insertOutgoing(
        conversationId: String,
        senderId: String,
        body: String,
        counter: Long = nextOutgoingCounter(senderId, conversationId),
        messageId: String = UUID.randomUUID().toString(),
        allowBlank: Boolean = false
    ): MessageRecord {
        validateBody(body, allowBlank)
        val now = System.currentTimeMillis()
        val record = MessageRecord(
            messageId, conversationId, senderId, counter, now, now, body, true, MessageRecord.SENT
        )
        insertRecord(record)
        return record
    }

    fun canAcceptIncoming(senderId: String, scope: String, counter: Long): Boolean = database.read { db ->
        val last = db.rawQuery(
            "SELECT last_received FROM counters WHERE sender_id=? AND scope=?",
            arrayOf(senderId, scope)
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        counter > last
    }

    fun insertIncoming(
        conversationId: String,
        senderId: String,
        messageId: String,
        counter: Long,
        timestamp: Long,
        body: String,
        allowBlank: Boolean = false,
        scope: String = conversationId
    ): Boolean {
        validateBody(body, allowBlank)
        UUID.fromString(messageId)
        val now = System.currentTimeMillis()
        val record = MessageRecord(
            messageId, conversationId, senderId, counter, timestamp, now, body, false, MessageRecord.DELIVERED
        )
        return database.transaction { db ->
            val duplicate = db.rawQuery("SELECT sender_id FROM messages WHERE id=?", arrayOf(messageId)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            if (duplicate != null) {
                check(duplicate == senderId) { "Message ID collision" }
                return@transaction false
            }
            val last = db.rawQuery(
                "SELECT last_received FROM counters WHERE sender_id=? AND scope=?",
                arrayOf(senderId, scope)
            ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
            if (counter <= last) return@transaction false
            insertRecordLocked(db, record)
            val lastSent = db.rawQuery(
                "SELECT last_sent FROM counters WHERE sender_id=? AND scope=?",
                arrayOf(senderId, scope)
            ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
            db.replace("counters", null, ContentValues().apply {
                put("sender_id", senderId)
                put("scope", scope)
                put("last_received", counter)
                put("last_sent", lastSent)
            })
            true
        }.also { if (it) refreshMessages(conversationId) }
    }

    fun acceptControl(senderId: String, scope: String, counter: Long): Boolean = database.transaction { db ->
        val last = db.rawQuery(
            "SELECT last_received FROM counters WHERE sender_id=? AND scope=?",
            arrayOf(senderId, scope)
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        if (counter <= last) return@transaction false
        val lastSent = db.rawQuery(
            "SELECT last_sent FROM counters WHERE sender_id=? AND scope=?",
            arrayOf(senderId, scope)
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        db.replace("counters", null, ContentValues().apply {
            put("sender_id", senderId)
            put("scope", scope)
            put("last_received", counter)
            put("last_sent", lastSent)
        })
        true
    }

    fun markDelivered(messageId: String): Boolean = database.write { db ->
        val values = ContentValues().apply { put("status", MessageRecord.DELIVERED) }
        db.update("messages", values, "id=? AND outgoing=1", arrayOf(messageId)) > 0
    }

    fun markFailed(messageId: String) {
        database.write { db ->
            val values = ContentValues().apply { put("status", MessageRecord.FAILED) }
            db.update("messages", values, "id=? AND outgoing=1", arrayOf(messageId))
        }
    }

    fun deleteConversation(conversationId: String) {
        database.write { it.delete("conversations", "id=?", arrayOf(conversationId)) }
        synchronized(messageStates) { messageStates[conversationId]?.value = emptyList() }
        refreshConversations()
    }

    fun clearHistory(conversationId: String) {
        database.write { it.delete("messages", "conversation_id=?", arrayOf(conversationId)) }
        refreshMessages(conversationId)
    }

    private fun insertRecord(record: MessageRecord) {
        database.write { insertRecordLocked(it, record) }
        refreshMessages(record.conversationId)
        refreshConversations()
    }

    private fun insertRecordLocked(db: net.sqlcipher.database.SQLiteDatabase, record: MessageRecord) {
        db.insertOrThrow("messages", null, ContentValues().apply {
            put("id", record.id)
            put("conversation_id", record.conversationId)
            put("sender_id", record.senderId)
            put("counter", record.counter)
            put("timestamp", record.timestamp)
            put("received_at", record.receivedAt)
            put("body", record.body.toByteArray(Charsets.UTF_8))
            put("outgoing", if (record.outgoing) 1 else 0)
            put("status", record.status)
        })
        val values = ContentValues().apply { put("updated_at", record.receivedAt) }
        db.update("conversations", values, "id=?", arrayOf(record.conversationId))
    }

    private fun loadMessages(conversationId: String): List<MessageRecord> = database.read { db ->
        db.rawQuery(
            "SELECT * FROM messages WHERE conversation_id=? ORDER BY timestamp, received_at",
            arrayOf(conversationId)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(MessageRecord(
                    cursor.string("id"), cursor.string("conversation_id"), cursor.string("sender_id"),
                    cursor.long("counter"), cursor.long("timestamp"), cursor.long("received_at"),
                    String(cursor.blob("body"), Charsets.UTF_8), cursor.int("outgoing") == 1,
                    cursor.string("status")
                ))
            }
        }
    }

    private fun refreshMessages(conversationId: String) {
        synchronized(messageStates) {
            messageStates[conversationId]?.value = loadMessages(conversationId)
        }
    }

    private fun refreshConversations() {
        conversationState.value = database.read { db ->
            db.rawQuery("SELECT * FROM conversations WHERE archived=0 ORDER BY updated_at DESC", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(ConversationRecord(
                        cursor.string("id"), cursor.string("type"), cursor.string("title"),
                        cursor.long("updated_at"), cursor.int("archived") == 1
                    ))
                }
            }
        }
    }

    companion object {
        fun validateBody(body: String, allowBlank: Boolean = false) {
            require((allowBlank || body.isNotBlank()) && body.toByteArray(Charsets.UTF_8).size <= Limits.MAX_MESSAGE_BYTES)
            require(body.none { it.isISOControl() && it != '\n' && it != '\t' })
        }
    }
}
