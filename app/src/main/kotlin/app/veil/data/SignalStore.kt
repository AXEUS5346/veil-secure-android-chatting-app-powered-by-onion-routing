package app.veil.data

import android.content.ContentValues
import net.sqlcipher.database.SQLiteDatabase
import org.signal.libsignal.protocol.state.IdentityKeyStore.IdentityChange
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.groups.state.SenderKeyStore
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.KyberPreKeyStore
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyStore
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SessionStore
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyStore
import java.util.UUID

class SignalStore(
    private val database: VeilDatabase,
    private val identity: () -> LocalIdentity
) : SignalProtocolStore,
    IdentityKeyStore,
    PreKeyStore,
    SessionStore,
    SignedPreKeyStore,
    KyberPreKeyStore,
    SenderKeyStore {

    override fun getIdentityKeyPair(): IdentityKeyPair = identity().signalIdentity
    override fun getLocalRegistrationId(): Int = identity().registrationId

    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityChange =
        database.transaction { db ->
            val existing = db.rawQuery("SELECT identity_key FROM identities WHERE address=?", arrayOf(address.name)).use {
                if (it.moveToFirst()) IdentityKey(it.getBlob(0)) else null
            }
            if (existing == null) {
                db.insertOrThrow("identities", null, ContentValues().apply {
                    put("address", address.name)
                    put("identity_key", identityKey.serialize())
                })
                IdentityChange.NEW_OR_UNCHANGED
            } else if (existing == identityKey) {
                IdentityChange.NEW_OR_UNCHANGED
            } else {
                IdentityChange.REPLACED_EXISTING
            }
        }

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
        direction: IdentityKeyStore.Direction
    ): Boolean = database.read { db ->
        db.rawQuery("SELECT identity_key FROM identities WHERE address=?", arrayOf(address.name)).use {
            !it.moveToFirst() || IdentityKey(it.getBlob(0)) == identityKey
        }
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? = database.read { db ->
        db.rawQuery("SELECT identity_key FROM identities WHERE address=?", arrayOf(address.name)).use {
            if (it.moveToFirst()) IdentityKey(it.getBlob(0)) else null
        }
    }

    override fun loadPreKey(preKeyId: Int): PreKeyRecord = database.read { db ->
        db.rawQuery("SELECT record FROM prekeys WHERE id=?", arrayOf(preKeyId.toString())).use {
            check(it.moveToFirst()); PreKeyRecord(it.getBlob(0))
        }
    }

    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) {
        database.write { db ->
            db.replace("prekeys", null, ContentValues().apply {
                put("id", preKeyId); put("record", record.serialize())
            })
        }
    }

    override fun containsPreKey(preKeyId: Int): Boolean = database.read { db ->
        db.rawQuery("SELECT 1 FROM prekeys WHERE id=?", arrayOf(preKeyId.toString())).use { it.moveToFirst() }
    }

    override fun removePreKey(preKeyId: Int) {
        database.write { it.delete("prekeys", "id=?", arrayOf(preKeyId.toString())) }
    }

    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord = database.read { db ->
        db.rawQuery("SELECT record FROM signed_prekeys WHERE id=?", arrayOf(signedPreKeyId.toString())).use {
            check(it.moveToFirst()); SignedPreKeyRecord(it.getBlob(0))
        }
    }

    override fun loadSignedPreKeys(): List<SignedPreKeyRecord> = database.read { db ->
        db.rawQuery("SELECT record FROM signed_prekeys ORDER BY id DESC", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(SignedPreKeyRecord(cursor.getBlob(0))) }
        }
    }

    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) {
        database.write { db ->
            db.replace("signed_prekeys", null, ContentValues().apply {
                put("id", signedPreKeyId); put("record", record.serialize())
            })
        }
    }

    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = database.read { db ->
        db.rawQuery("SELECT 1 FROM signed_prekeys WHERE id=?", arrayOf(signedPreKeyId.toString())).use { it.moveToFirst() }
    }

    override fun removeSignedPreKey(signedPreKeyId: Int) {
        database.write { it.delete("signed_prekeys", "id=?", arrayOf(signedPreKeyId.toString())) }
    }

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord = database.read { db ->
        db.rawQuery("SELECT record FROM kyber_prekeys WHERE id=?", arrayOf(kyberPreKeyId.toString())).use {
            check(it.moveToFirst()); KyberPreKeyRecord(it.getBlob(0))
        }
    }

    override fun loadKyberPreKeys(): List<KyberPreKeyRecord> = database.read { db ->
        db.rawQuery("SELECT record FROM kyber_prekeys ORDER BY id DESC", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(KyberPreKeyRecord(cursor.getBlob(0))) }
        }
    }

    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) {
        database.write { db ->
            db.replace("kyber_prekeys", null, ContentValues().apply {
                put("id", kyberPreKeyId); put("record", record.serialize())
            })
        }
    }

    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = database.read { db ->
        db.rawQuery("SELECT 1 FROM kyber_prekeys WHERE id=?", arrayOf(kyberPreKeyId.toString())).use { it.moveToFirst() }
    }

    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        database.transaction { db ->
            val key = baseKey.serialize()
            val reused = db.rawQuery(
                "SELECT 1 FROM used_kyber WHERE kyber_id=? AND signed_id=? AND base_key=?",
                arrayOf(kyberPreKeyId.toString(), signedPreKeyId.toString(), key)
            ).use { it.moveToFirst() }
            if (reused) throw ReusedBaseKeyException()
            db.insertOrThrow("used_kyber", null, ContentValues().apply {
                put("kyber_id", kyberPreKeyId)
                put("signed_id", signedPreKeyId)
                put("base_key", key)
            })
            db.delete("kyber_prekeys", "id=?", arrayOf(kyberPreKeyId.toString()))
        }
    }

    override fun loadSession(address: SignalProtocolAddress): SessionRecord = database.read { db ->
        db.rawQuery("SELECT record FROM sessions WHERE address=?", arrayOf(address.name)).use {
            if (it.moveToFirst()) SessionRecord(it.getBlob(0)) else SessionRecord()
        }
    }

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        addresses.map(::loadSession)

    override fun getSubDeviceSessions(name: String): List<Int> = emptyList()

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
        database.write { db ->
            db.replace("sessions", null, ContentValues().apply {
                put("address", address.name); put("record", record.serialize())
            })
        }
    }

    override fun containsSession(address: SignalProtocolAddress): Boolean = database.read { db ->
        db.rawQuery("SELECT 1 FROM sessions WHERE address=?", arrayOf(address.name)).use { it.moveToFirst() }
    }

    override fun deleteSession(address: SignalProtocolAddress) {
        database.write { it.delete("sessions", "address=?", arrayOf(address.name)) }
    }

    override fun deleteAllSessions(name: String) {
        database.write { it.delete("sessions", "address=?", arrayOf(name)) }
    }

    override fun storeSenderKey(
        sender: SignalProtocolAddress,
        distributionId: UUID,
        record: SenderKeyRecord
    ) {
        database.write { db ->
            db.replace("sender_keys", null, ContentValues().apply {
                put("sender", sender.name)
                put("distribution_id", distributionId.toString())
                put("record", record.serialize())
            })
        }
    }

    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? =
        database.read { db ->
            db.rawQuery(
                "SELECT record FROM sender_keys WHERE sender=? AND distribution_id=?",
                arrayOf(sender.name, distributionId.toString())
            ).use { if (it.moveToFirst()) SenderKeyRecord(it.getBlob(0)) else null }
        }

    fun deleteSenderKey(sender: SignalProtocolAddress, distributionId: UUID) {
        database.write {
            it.delete("sender_keys", "sender=? AND distribution_id=?", arrayOf(sender.name, distributionId.toString()))
        }
    }

    fun deleteUnknownState(userId: String) {
        database.write { db ->
            db.delete("sessions", "address=?", arrayOf(userId))
            db.delete("identities", "address=?", arrayOf(userId))
            db.delete("counters", "sender_id=?", arrayOf(userId))
        }
    }

    companion object {
        fun deleteUserState(db: SQLiteDatabase, userId: String) {
            db.delete("sessions", "address=?", arrayOf(userId))
            db.delete("identities", "address=?", arrayOf(userId))
            db.delete("sender_keys", "sender=?", arrayOf(userId))
            db.delete("counters", "sender_id=?", arrayOf(userId))
        }
    }
}
