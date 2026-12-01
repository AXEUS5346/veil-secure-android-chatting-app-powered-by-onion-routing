package app.veil.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import app.veil.crypto.KeyVault
import net.sqlcipher.database.SQLiteDatabase
import net.sqlcipher.database.SQLiteOpenHelper

class VeilDatabase(
    context: Context,
    keyVault: KeyVault,
    private val databaseName: String = "veil.db"
) {
    private val key = keyVault.databaseKey()
    private val helper = object : SQLiteOpenHelper(
        context,
        databaseName,
        null,
        DATABASE_VERSION
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            SCHEMA.trim().split(';').filter { it.isNotBlank() }.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            error("Unsupported database upgrade from $oldVersion to $newVersion")
        }

        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onOpen(db: SQLiteDatabase) {
            db.rawQuery("PRAGMA secure_delete=ON", null).close()
            db.rawQuery("PRAGMA cipher_version", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0).isNotBlank()) { "SQLCipher is not active" }
            }
        }
    }

    init {
        SQLiteDatabase.loadLibs(context)
    }

    fun <T> read(block: (SQLiteDatabase) -> T): T = synchronized(this) {
        block(helper.getReadableDatabase(key))
    }

    fun <T> write(block: (SQLiteDatabase) -> T): T = synchronized(this) {
        block(helper.getWritableDatabase(key))
    }

    fun <T> transaction(block: (SQLiteDatabase) -> T): T = synchronized(this) {
        val db = helper.getWritableDatabase(key)
        db.beginTransaction()
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun close() {
        synchronized(this) {
            helper.close()
            key.fill(0)
        }
    }

    companion object {
        private const val DATABASE_VERSION = 1

        private val SCHEMA = """
            CREATE TABLE meta (
                key TEXT PRIMARY KEY,
                value BLOB NOT NULL
            );
            CREATE TABLE local_identity (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                user_id TEXT NOT NULL UNIQUE,
                display_name TEXT NOT NULL,
                signal_identity BLOB NOT NULL,
                signing_public BLOB NOT NULL,
                signing_secret BLOB NOT NULL,
                registration_id INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE contacts (
                user_id TEXT PRIMARY KEY,
                display_name TEXT NOT NULL,
                onion_address TEXT NOT NULL UNIQUE,
                identity_key BLOB NOT NULL,
                signing_key BLOB NOT NULL,
                registration_id INTEGER NOT NULL,
                signed_prekey_id INTEGER NOT NULL,
                signed_prekey_public BLOB NOT NULL,
                signed_prekey_signature BLOB NOT NULL,
                kyber_prekey_id INTEGER NOT NULL,
                kyber_prekey_public BLOB NOT NULL,
                kyber_prekey_signature BLOB NOT NULL,
                prekey_id INTEGER NOT NULL,
                prekey_public BLOB,
                tor_auth_private BLOB NOT NULL,
                tor_auth_key TEXT NOT NULL,
                inbound_auth_key TEXT NOT NULL,
                verified INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE pending_invites (
                invite_id TEXT PRIMARY KEY,
                secret_hash BLOB NOT NULL,
                expires_at INTEGER NOT NULL,
                used INTEGER NOT NULL DEFAULT 0,
                paired_user_id TEXT,
                inbound_auth_key TEXT NOT NULL,
                tor_auth_private BLOB NOT NULL,
                reservation_id TEXT NOT NULL,
                prekey_id INTEGER NOT NULL,
                kyber_id INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE key_reservations (
                id TEXT PRIMARY KEY,
                prekey_id INTEGER NOT NULL,
                kyber_id INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE sessions (
                address TEXT PRIMARY KEY,
                record BLOB NOT NULL
            );
            CREATE TABLE identities (
                address TEXT PRIMARY KEY,
                identity_key BLOB NOT NULL
            );
            CREATE TABLE prekeys (
                id INTEGER PRIMARY KEY,
                record BLOB NOT NULL
            );
            CREATE TABLE signed_prekeys (
                id INTEGER PRIMARY KEY,
                record BLOB NOT NULL
            );
            CREATE TABLE kyber_prekeys (
                id INTEGER PRIMARY KEY,
                record BLOB NOT NULL
            );
            CREATE TABLE used_kyber (
                kyber_id INTEGER NOT NULL,
                signed_id INTEGER NOT NULL,
                base_key BLOB NOT NULL,
                PRIMARY KEY (kyber_id, signed_id, base_key)
            );
            CREATE TABLE sender_keys (
                sender TEXT NOT NULL,
                distribution_id TEXT NOT NULL,
                record BLOB NOT NULL,
                PRIMARY KEY (sender, distribution_id)
            );
            CREATE TABLE counters (
                sender_id TEXT NOT NULL,
                scope TEXT NOT NULL,
                last_received INTEGER NOT NULL DEFAULT 0,
                last_sent INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (sender_id, scope)
            );
            CREATE TABLE conversations (
                id TEXT PRIMARY KEY,
                type TEXT NOT NULL,
                title TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                archived INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE messages (
                id TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                sender_id TEXT NOT NULL,
                counter INTEGER NOT NULL,
                timestamp INTEGER NOT NULL,
                received_at INTEGER NOT NULL,
                body BLOB NOT NULL,
                outgoing INTEGER NOT NULL,
                status TEXT NOT NULL,
                FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
            );
            CREATE INDEX messages_conversation ON messages(conversation_id, timestamp);
            CREATE TABLE attachments (
                id TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                sender_id TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                size INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                media_key BLOB NOT NULL,
                file_name TEXT NOT NULL,
                width INTEGER NOT NULL DEFAULT 0,
                height INTEGER NOT NULL DEFAULT 0,
                duration_millis INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL,
                received_chunks INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
            );
            CREATE TABLE message_attachments (
                message_id TEXT PRIMARY KEY,
                attachment_id TEXT NOT NULL UNIQUE,
                FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE,
                FOREIGN KEY (attachment_id) REFERENCES attachments(id) ON DELETE CASCADE
            );
            CREATE TABLE reactions (
                message_id TEXT NOT NULL,
                sender_id TEXT NOT NULL,
                emoji TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                PRIMARY KEY (message_id, sender_id, emoji),
                FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE
            );
            CREATE TABLE groups (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                owner_id TEXT NOT NULL,
                epoch INTEGER NOT NULL,
                state TEXT NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE group_members (
                group_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                display_name TEXT NOT NULL,
                identity_key BLOB NOT NULL,
                signing_key BLOB NOT NULL,
                distribution_id TEXT NOT NULL,
                PRIMARY KEY (group_id, user_id),
                FOREIGN KEY (group_id) REFERENCES groups(id) ON DELETE CASCADE
            );
            CREATE TABLE group_packages (
                group_id TEXT NOT NULL,
                epoch INTEGER NOT NULL,
                sender_id TEXT NOT NULL,
                recipient_id TEXT NOT NULL,
                distribution_id TEXT NOT NULL,
                sealed_key BLOB NOT NULL,
                PRIMARY KEY (group_id, epoch, sender_id, recipient_id),
                FOREIGN KEY (group_id) REFERENCES groups(id) ON DELETE CASCADE
            );
            CREATE TABLE group_ready (
                group_id TEXT NOT NULL,
                epoch INTEGER NOT NULL,
                user_id TEXT NOT NULL,
                PRIMARY KEY (group_id, epoch, user_id),
                FOREIGN KEY (group_id) REFERENCES groups(id) ON DELETE CASCADE
            );
        """.trimIndent()
    }
}

fun Cursor.string(column: String): String = getString(getColumnIndexOrThrow(column))
fun Cursor.long(column: String): Long = getLong(getColumnIndexOrThrow(column))
fun Cursor.int(column: String): Int = getInt(getColumnIndexOrThrow(column))
fun Cursor.blob(column: String): ByteArray = getBlob(getColumnIndexOrThrow(column))
fun Cursor.nullableBlob(column: String): ByteArray? =
    if (isNull(getColumnIndexOrThrow(column))) null else blob(column)

