package app.veil.data

import app.veil.crypto.VeilCrypto
import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.signal.libsignal.protocol.IdentityKeyPair

class IdentityRepository(private val database: VeilDatabase) {
    private val state = MutableStateFlow<LocalIdentity?>(null)

    val current: StateFlow<LocalIdentity?> = state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        state.value = database.read { db ->
            db.rawQuery("SELECT * FROM local_identity WHERE id=1", null).use { cursor ->
                if (!cursor.moveToFirst()) return@read null
                LocalIdentity(
                    userId = cursor.string("user_id"),
                    displayName = cursor.string("display_name"),
                    signalIdentity = IdentityKeyPair(cursor.blob("signal_identity")),
                    signingPublic = cursor.blob("signing_public"),
                    signingSecret = cursor.blob("signing_secret"),
                    registrationId = cursor.int("registration_id"),
                    createdAt = cursor.long("created_at"),
                    onionAddress = database.read { metaDb ->
                        metaDb.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(KEY_ONION)).use {
                            if (it.moveToFirst()) String(it.blob("value"), Charsets.UTF_8) else null
                        }
                    }
                )
            }
        }
    }

    fun create(displayName: String): LocalIdentity {
        require(Limits.validDisplayName(displayName)) { "Invalid display name" }
        return database.transaction { db ->
            db.rawQuery("SELECT id FROM local_identity WHERE id=1", null).use {
                if (it.moveToFirst()) error("Identity already exists")
            }
            val signalIdentity = IdentityKeyPair.generate()
            val userId = Encoding.userId(signalIdentity.publicKey.serialize())
            val registrationId = VeilCrypto.randomBytes(2).let {
                ((it[0].toInt() and 0xff) shl 8) or (it[1].toInt() and 0xff)
            }.let { if (it == 0) 1 else it }
            val (signingPublic, signingSecret) = VeilCrypto.signingKeyPair()
            val now = System.currentTimeMillis()
            val values = android.content.ContentValues().apply {
                put("id", 1)
                put("user_id", userId)
                put("display_name", displayName.trim())
                put("signal_identity", signalIdentity.serialize())
                put("signing_public", signingPublic)
                put("signing_secret", signingSecret)
                put("registration_id", registrationId)
                put("created_at", now)
            }
            db.insertOrThrow("local_identity", null, values)
            LocalIdentity(userId, displayName.trim(), signalIdentity, signingPublic, signingSecret, registrationId, now, null)
                .also { state.value = it }
        }
    }

    fun requireIdentity(): LocalIdentity = checkNotNull(state.value) { "Identity has not been created" }

    fun setOnionAddress(address: String) {
        require(Limits.validOnionAddress(address))
        database.write { db ->
            db.replace("meta", null, android.content.ContentValues().apply {
                put("key", KEY_ONION)
                put("value", address.toByteArray())
            })
        }
        refresh()
    }

    fun updateDisplayName(name: String) {
        require(Limits.validDisplayName(name))
        database.write { db ->
            val values = android.content.ContentValues().apply { put("display_name", name.trim()) }
            db.update("local_identity", values, "id=1", null)
        }
        refresh()
    }

    companion object {
        private const val KEY_ONION = "onion_address_v1"
    }
}
