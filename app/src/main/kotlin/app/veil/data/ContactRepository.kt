package app.veil.data

import app.veil.protocol.ContactCard
import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import app.veil.protocol.Signing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.signal.libsignal.protocol.IdentityKey

class ContactRepository(private val database: VeilDatabase) {
    private val state = MutableStateFlow<List<ContactRecord>>(emptyList())

    val contacts: StateFlow<List<ContactRecord>> = state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        state.value = database.read { db ->
            db.rawQuery("SELECT * FROM contacts ORDER BY display_name COLLATE NOCASE", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.contact())
                }
            }
        }
    }

    fun get(userId: String): ContactRecord? = state.value.firstOrNull { it.userId == userId }

    fun require(userId: String): ContactRecord = get(userId) ?: error("Unknown contact")

    fun add(
        card: ContactCard,
        torAuthPrivate: ByteArray,
        torAuthKey: String = "out:${card.userId}",
        inboundAuthKey: String = "in:${card.userId}"
    ): ContactRecord {
        validateCard(card)
        require(torAuthPrivate.size == 32)
        require(torAuthKey.length in 1..128)
        get(card.userId)?.let { existing ->
            require(existing.identityKey.serialize().contentEquals(Encoding.decodeBase64Url(card.identityKey))) {
                "Contact identity changed"
            }
            require(existing.signingKey.contentEquals(Encoding.decodeBase64Url(card.signingKey))) {
                "Contact signing key changed"
            }
            return existing
        }
        val record = ContactRecord(
            userId = card.userId,
            displayName = card.displayName,
            onionAddress = card.onionAddress,
            identityKey = IdentityKey(Encoding.decodeBase64Url(card.identityKey)),
            signingKey = Encoding.decodeBase64Url(card.signingKey),
            registrationId = card.registrationId,
            signedPreKeyId = card.signedPreKeyId,
            signedPreKeyPublic = Encoding.decodeBase64Url(card.signedPreKeyPublic),
            signedPreKeySignature = Encoding.decodeBase64Url(card.signedPreKeySignature),
            kyberPreKeyId = card.kyberPreKeyId,
            kyberPreKeyPublic = Encoding.decodeBase64Url(card.kyberPreKeyPublic),
            kyberPreKeySignature = Encoding.decodeBase64Url(card.kyberPreKeySignature),
            preKeyId = card.preKeyId,
            preKeyPublic = card.preKeyPublic?.let(Encoding::decodeBase64Url),
            torAuthPrivate = torAuthPrivate,
            torAuthKey = torAuthKey,
            inboundAuthKey = inboundAuthKey,
            verified = false,
            createdAt = System.currentTimeMillis()
        )
        database.write { db ->
            val values = android.content.ContentValues().apply {
                put("user_id", record.userId)
                put("display_name", record.displayName)
                put("onion_address", record.onionAddress)
                put("identity_key", record.identityKey.serialize())
                put("signing_key", record.signingKey)
                put("registration_id", record.registrationId)
                put("signed_prekey_id", record.signedPreKeyId)
                put("signed_prekey_public", record.signedPreKeyPublic)
                put("signed_prekey_signature", record.signedPreKeySignature)
                put("kyber_prekey_id", record.kyberPreKeyId)
                put("kyber_prekey_public", record.kyberPreKeyPublic)
                put("kyber_prekey_signature", record.kyberPreKeySignature)
                put("prekey_id", record.preKeyId)
                put("prekey_public", record.preKeyPublic)
                put("tor_auth_private", record.torAuthPrivate)
                put("tor_auth_key", record.torAuthKey)
                put("inbound_auth_key", record.inboundAuthKey)
                put("verified", 0)
                put("created_at", record.createdAt)
            }
            db.insertWithOnConflict("contacts", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        }
        refresh()
        return get(record.userId) ?: error("Contact already exists with a different identity")
    }

    fun markVerified(userId: String) {
        database.write { db ->
            val values = android.content.ContentValues().apply { put("verified", 1) }
            db.update("contacts", values, "user_id=?", arrayOf(userId))
        }
        refresh()
    }

    fun delete(userId: String) {
        database.transaction { db ->
            db.delete("contacts", "user_id=?", arrayOf(userId))
            db.delete("conversations", "id=?", arrayOf(ConversationRecord.directId(userId)))
            SignalStore.deleteUserState(db, userId)
        }
        refresh()
    }

    companion object {
        fun validateCard(card: ContactCard) {
            require(card.version == Limits.PROTOCOL_VERSION)
            require(Limits.validUserId(card.userId))
            require(Limits.validDisplayName(card.displayName))
            require(Limits.validOnionAddress(card.onionAddress))
            require(card.registrationId in 1..65535)
            require(card.signedPreKeyId > 0 && card.kyberPreKeyId > 0 && card.preKeyId >= -1)
            require((card.preKeyId == -1) == (card.preKeyPublic == null))
            if (card.preKeyPublic != null) require(Encoding.decodeBase64Url(card.preKeyPublic).size == 33)
            require(Encoding.decodeBase64Url(card.signingKey).size == 32)
            val identity = Encoding.decodeBase64Url(card.identityKey)
            require(identity.size == 33)
            require(Encoding.decodeBase64Url(card.signedPreKeySignature).size == 64)
            require(Encoding.decodeBase64Url(card.kyberPreKeySignature).size == 64)
            require(card.userId == Encoding.userId(identity))
            val proof = Encoding.decodeBase64Url(card.identitySignature)
            require(proof.size == 64)
            check(IdentityKey(identity).publicKey.verifySignature(Signing.contactCardBytes(card), proof)) {
                "Contact card is not signed by its Signal identity"
            }
        }
    }
}

internal fun android.database.Cursor.contact(): ContactRecord = ContactRecord(
    userId = string("user_id"),
    displayName = string("display_name"),
    onionAddress = string("onion_address"),
    identityKey = IdentityKey(blob("identity_key")),
    signingKey = blob("signing_key"),
    registrationId = int("registration_id"),
    signedPreKeyId = int("signed_prekey_id"),
    signedPreKeyPublic = blob("signed_prekey_public"),
    signedPreKeySignature = blob("signed_prekey_signature"),
    kyberPreKeyId = int("kyber_prekey_id"),
    kyberPreKeyPublic = blob("kyber_prekey_public"),
    kyberPreKeySignature = blob("kyber_prekey_signature"),
    preKeyId = int("prekey_id"),
    preKeyPublic = nullableBlob("prekey_public"),
    torAuthPrivate = blob("tor_auth_private"),
    torAuthKey = string("tor_auth_key"),
    inboundAuthKey = string("inbound_auth_key"),
    verified = int("verified") == 1,
    createdAt = long("created_at")
)
