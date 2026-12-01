package app.veil.data

import android.content.ContentValues
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

class PreKeyManager(
    private val database: VeilDatabase,
    private val identity: () -> app.veil.data.LocalIdentity
) {
    fun ensureSupply(minimumEc: Int = 40, minimumKyber: Int = 40) {
        database.transaction { db ->
            val ecCount = availableEcCount(db)
            repeat((minimumEc - ecCount).coerceAtLeast(0)) { generateEcPreKey(db) }

            val kyberCount = availableKyberCount(db)
            repeat((minimumKyber - kyberCount).coerceAtLeast(0)) { generateKyberPreKey(db) }

            if (!hasSignedPreKey(db)) generateSignedPreKey(db)
        }
    }

    fun reserveInviteKeys(): ReservedKeys = database.transaction { db ->
        ensureSupplyLocked(db)
        val ec = db.rawQuery(
            "SELECT id FROM prekeys WHERE id NOT IN (SELECT prekey_id FROM pending_invites WHERE used=0) AND id NOT IN (SELECT prekey_id FROM key_reservations) ORDER BY id LIMIT 1",
            null
        ).use { check(it.moveToFirst()); it.getInt(0) }
        val kyber = db.rawQuery(
            "SELECT id FROM kyber_prekeys WHERE id NOT IN (SELECT kyber_id FROM pending_invites WHERE used=0) AND id NOT IN (SELECT kyber_id FROM key_reservations) ORDER BY id LIMIT 1",
            null
        ).use { check(it.moveToFirst()); it.getInt(0) }
        val reservationId = java.util.UUID.randomUUID().toString()
        db.insertOrThrow("key_reservations", null, ContentValues().apply {
            put("id", reservationId); put("prekey_id", ec); put("kyber_id", kyber)
            put("created_at", System.currentTimeMillis())
        })
        ReservedKeys(ec, kyber, reservationId)
    }

    fun currentSignedPreKey(): SignedPreKeyRecord = database.read { db ->
        db.rawQuery("SELECT record FROM signed_prekeys ORDER BY id DESC LIMIT 1", null).use {
            check(it.moveToFirst()); SignedPreKeyRecord(it.getBlob(0))
        }
    }

    fun loadEc(id: Int): PreKeyRecord? = database.read { db ->
        db.rawQuery("SELECT record FROM prekeys WHERE id=?", arrayOf(id.toString())).use {
            if (it.moveToFirst()) PreKeyRecord(it.getBlob(0)) else null
        }
    }

    fun loadKyber(id: Int): KyberPreKeyRecord? = database.read { db ->
        db.rawQuery("SELECT record FROM kyber_prekeys WHERE id=?", arrayOf(id.toString())).use {
            if (it.moveToFirst()) KyberPreKeyRecord(it.getBlob(0)) else null
        }
    }

    private fun ensureSupplyLocked(db: net.sqlcipher.database.SQLiteDatabase) {
        val ecCount = availableEcCount(db)
        repeat((40 - ecCount).coerceAtLeast(0)) { generateEcPreKey(db) }
        val kyberCount = availableKyberCount(db)
        repeat((40 - kyberCount).coerceAtLeast(0)) { generateKyberPreKey(db) }
        if (!hasSignedPreKey(db)) generateSignedPreKey(db)
    }

    private fun hasSignedPreKey(db: net.sqlcipher.database.SQLiteDatabase): Boolean =
        db.rawQuery("SELECT 1 FROM signed_prekeys LIMIT 1", null).use { it.moveToFirst() }

    private fun availableEcCount(db: net.sqlcipher.database.SQLiteDatabase): Int =
        db.rawQuery(
            "SELECT COUNT(*) FROM prekeys WHERE id NOT IN (SELECT prekey_id FROM pending_invites WHERE used=0) AND id NOT IN (SELECT prekey_id FROM key_reservations)",
            null
        ).use { it.moveToFirst(); it.getInt(0) }

    private fun availableKyberCount(db: net.sqlcipher.database.SQLiteDatabase): Int =
        db.rawQuery(
            "SELECT COUNT(*) FROM kyber_prekeys WHERE id NOT IN (SELECT kyber_id FROM pending_invites WHERE used=0) AND id NOT IN (SELECT kyber_id FROM key_reservations)",
            null
        ).use { it.moveToFirst(); it.getInt(0) }

    private fun generateEcPreKey(db: net.sqlcipher.database.SQLiteDatabase) {
        val record = PreKeyRecord(nextId(db, "prekeys"), ECKeyPair.generate())
        db.insertOrThrow("prekeys", null, ContentValues().apply {
            put("id", record.id)
            put("record", record.serialize())
        })
    }

    private fun generateKyberPreKey(db: net.sqlcipher.database.SQLiteDatabase) {
        val now = System.currentTimeMillis()
        val keyPair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val signature = identity().signalIdentity.privateKey.calculateSignature(keyPair.publicKey.serialize())
        val signedRecord = KyberPreKeyRecord(nextId(db, "kyber_prekeys"), now, keyPair, signature)
        db.insertOrThrow("kyber_prekeys", null, ContentValues().apply {
            put("id", signedRecord.id)
            put("record", signedRecord.serialize())
        })
    }

    private fun generateSignedPreKey(db: net.sqlcipher.database.SQLiteDatabase) {
        val keyPair = ECKeyPair.generate()
        val signature = identity().signalIdentity.privateKey.calculateSignature(keyPair.publicKey.serialize())
        val record = SignedPreKeyRecord(nextId(db, "signed_prekeys"), System.currentTimeMillis(), keyPair, signature)
        db.insertOrThrow("signed_prekeys", null, ContentValues().apply {
            put("id", record.id)
            put("record", record.serialize())
        })
    }

    private fun nextId(db: net.sqlcipher.database.SQLiteDatabase, table: String): Int {
        val key = "next_id_$table"
        val current = db.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(key)).use {
            if (it.moveToFirst()) String(it.getBlob(0), Charsets.UTF_8).toInt() else 1
        }
        val next = if (current == Int.MAX_VALUE) 1 else current + 1
        db.replace("meta", null, ContentValues().apply {
            put("key", key)
            put("value", next.toString().toByteArray())
        })
        return current
    }

    data class ReservedKeys(val preKeyId: Int, val kyberPreKeyId: Int, val reservationId: String)
}
