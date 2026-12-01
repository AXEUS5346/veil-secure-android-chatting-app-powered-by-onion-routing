package app.veil.data

import android.content.ContentValues
import app.veil.crypto.VeilCrypto
import app.veil.protocol.CanonicalJson
import app.veil.protocol.ContactCard
import app.veil.protocol.Encoding
import app.veil.protocol.InvitePayload
import app.veil.protocol.Limits
import app.veil.protocol.SignedInvite
import app.veil.protocol.Signing
import kotlinx.serialization.Serializable
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey
import java.util.UUID

class InviteManager(
    private val database: VeilDatabase,
    private val identityRepository: IdentityRepository,
    private val preKeyManager: PreKeyManager
) {
    fun create(validityMillis: Long = 24 * 60 * 60 * 1000L): SignedInvite {
        require(validityMillis in 60_000..7 * 24 * 60 * 60 * 1000L)
        val identity = identityRepository.requireIdentity()
        val onion = identity.onionAddress ?: error("Tor onion address is not ready")
        val reserved = preKeyManager.reserveInviteKeys()
        val ec = preKeyManager.loadEc(reserved.preKeyId) ?: error("Missing prekey")
        val kyber = preKeyManager.loadKyber(reserved.kyberPreKeyId) ?: error("Missing Kyber prekey")
        val signed = preKeyManager.currentSignedPreKey()
        val pairingSecret = Encoding.base64Url(VeilCrypto.randomBytes(32))
        val (_, torSecret) = VeilCrypto.torClientAuthKeyPair()
        val now = System.currentTimeMillis()
        val unsignedCard = ContactCard(
            userId = identity.userId,
            displayName = identity.displayName,
            onionAddress = onion,
            identityKey = Encoding.base64Url(identity.signalIdentity.publicKey.serialize()),
            signingKey = Encoding.base64Url(identity.signingPublic),
            registrationId = identity.registrationId,
            signedPreKeyId = signed.id,
            signedPreKeyPublic = Encoding.base64Url(signed.keyPair.publicKey.serialize()),
            signedPreKeySignature = Encoding.base64Url(signed.signature),
            kyberPreKeyId = kyber.id,
            kyberPreKeyPublic = Encoding.base64Url(kyber.keyPair.publicKey.serialize()),
            kyberPreKeySignature = Encoding.base64Url(kyber.signature),
            preKeyId = ec.id,
            preKeyPublic = Encoding.base64Url(ec.keyPair.publicKey.serialize())
        )
        val card = unsignedCard.copy(identitySignature = Encoding.base64Url(
            identity.signalIdentity.privateKey.calculateSignature(Signing.contactCardBytes(unsignedCard))
        ))
        val unsigned = SignedInvite(
            InvitePayload(
                inviteId = UUID.randomUUID().toString(),
                expiresAt = now + validityMillis,
                createdAt = now,
                pairingSecret = pairingSecret,
                torClientAuthPrivate = Encoding.base32(torSecret),
                card = card
            ),
            ""
        )
        val signedInvite = unsigned.copy(
            signature = Encoding.base64Url(VeilCrypto.sign(Signing.inviteBytes(unsigned), identity.signingSecret))
        )
        database.write { db ->
            db.insertOrThrow("pending_invites", null, ContentValues().apply {
                put("invite_id", signedInvite.payload.inviteId)
                put("secret_hash", Encoding.sha256(Encoding.decodeBase64Url(pairingSecret)))
                put("expires_at", signedInvite.payload.expiresAt)
                put("used", 0)
                put("inbound_auth_key", "in:invite:${signedInvite.payload.inviteId}")
                put("tor_auth_private", torSecret)
                put("reservation_id", reserved.reservationId)
                put("prekey_id", reserved.preKeyId)
                put("kyber_id", reserved.kyberPreKeyId)
                put("created_at", now)
            })
        }
        return signedInvite
    }

    fun savePending(encoded: String) {
        val invite = decode(encoded)
        database.write { db ->
            db.replace("meta", null, ContentValues().apply {
                put("key", KEY_PENDING_INVITE); put("value", encoded.toByteArray(Charsets.UTF_8))
            })
            // Remembering when the attempt started is what lets a pairing that never completed be
            // abandoned instead of blocking every later invite.
            db.replace("meta", null, ContentValues().apply {
                put("key", KEY_PAIRING_STARTED)
                put("value", System.currentTimeMillis().toString().toByteArray(Charsets.UTF_8))
            })
        }
    }

    /** When the current pairing attempt started, or null when nothing is pending. */
    fun pairingStartedAt(): Long? = database.read { db ->
        db.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(KEY_PAIRING_STARTED)).use {
            if (!it.moveToFirst()) null else String(it.getBlob(0), Charsets.UTF_8).toLongOrNull()
        }
    }

    fun clearPairingStartedAt() {
        database.write { it.delete("meta", "key=?", arrayOf(KEY_PAIRING_STARTED)) }
    }

    fun pendingInvite(): SignedInvite? = database.read { db ->
        db.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(KEY_PENDING_INVITE)).use {
            if (!it.moveToFirst()) null else String(it.getBlob(0), Charsets.UTF_8)
        }
    }?.let(::decode)

    fun expiredPendingInvite(): SignedInvite? = database.read { db ->
        db.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(KEY_PENDING_INVITE)).use {
            if (!it.moveToFirst()) null else String(it.getBlob(0), Charsets.UTF_8)
        }
    }?.let { encoded ->
        CanonicalJson.json.decodeFromString(SignedInvite.serializer(), encoded).takeIf {
            it.payload.expiresAt <= System.currentTimeMillis()
        }
    }

    fun clearPending() {
        database.write {
            it.delete("meta", "key=?", arrayOf(KEY_PENDING_INVITE))
            it.delete("meta", "key=?", arrayOf(KEY_PAIRING_STARTED))
        }
    }

    fun createLocalCard(): ContactCard {
        val identity = identityRepository.requireIdentity()
        val onion = identity.onionAddress ?: error("Tor onion address is not ready")
        val reserved = preKeyManager.reserveInviteKeys()
        val ec = preKeyManager.loadEc(reserved.preKeyId) ?: error("Missing prekey")
        val kyber = preKeyManager.loadKyber(reserved.kyberPreKeyId) ?: error("Missing Kyber prekey")
        val signed = preKeyManager.currentSignedPreKey()
        val unsignedCard = ContactCard(
            userId = identity.userId,
            displayName = identity.displayName,
            onionAddress = onion,
            identityKey = Encoding.base64Url(identity.signalIdentity.publicKey.serialize()),
            signingKey = Encoding.base64Url(identity.signingPublic),
            registrationId = identity.registrationId,
            signedPreKeyId = signed.id,
            signedPreKeyPublic = Encoding.base64Url(signed.keyPair.publicKey.serialize()),
            signedPreKeySignature = Encoding.base64Url(signed.signature),
            kyberPreKeyId = kyber.id,
            kyberPreKeyPublic = Encoding.base64Url(kyber.keyPair.publicKey.serialize()),
            kyberPreKeySignature = Encoding.base64Url(kyber.signature),
            preKeyId = ec.id,
            preKeyPublic = Encoding.base64Url(ec.keyPair.publicKey.serialize())
        )
        return unsignedCard.copy(identitySignature = Encoding.base64Url(
            identity.signalIdentity.privateKey.calculateSignature(Signing.contactCardBytes(unsignedCard))
        ))
    }

    fun savePairingLocal(state: PairingLocalState) {
        ContactRepository.validateCard(state.card)
        require(Encoding.decodeBase32(state.torAuthPrivate).size == 32)
        database.write { db ->
            db.replace("meta", null, ContentValues().apply {
                put("key", KEY_PAIRING_LOCAL)
                put("value", CanonicalJson.json.encodeToString(PairingLocalState.serializer(), state).toByteArray())
            })
        }
    }

    fun pairingLocal(): PairingLocalState? = database.read { db ->
        db.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(KEY_PAIRING_LOCAL)).use {
            if (it.moveToFirst()) String(it.getBlob(0), Charsets.UTF_8) else null
        }
    }?.let { CanonicalJson.json.decodeFromString(PairingLocalState.serializer(), it) }

    fun clearPairingLocal() {
        database.write { it.delete("meta", "key=?", arrayOf(KEY_PAIRING_LOCAL)) }
    }

    fun responseCard(userId: String): ContactCard? = database.read { db ->
        db.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf("$KEY_RESPONSE_CARD:$userId")).use {
            if (it.moveToFirst()) CanonicalJson.json.decodeFromString(
                ContactCard.serializer(), String(it.getBlob(0), Charsets.UTF_8)
            ) else null
        }
    }

    fun saveResponseCard(userId: String, card: ContactCard) {
        require(card.userId == identityRepository.requireIdentity().userId)
        database.write { db ->
            db.replace("meta", null, ContentValues().apply {
                put("key", "$KEY_RESPONSE_CARD:$userId")
                put("value", CanonicalJson.json.encodeToString(ContactCard.serializer(), card).toByteArray())
            })
        }
    }

    fun expiredInvites(): List<String> = database.read { db ->
        db.rawQuery(
            "SELECT invite_id FROM pending_invites WHERE expires_at<=?",
            arrayOf(System.currentTimeMillis().toString())
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    fun deleteInvite(inviteId: String) {
        database.transaction { db ->
            val reservation = db.rawQuery(
                "SELECT reservation_id FROM pending_invites WHERE invite_id=?", arrayOf(inviteId)
            ).use { if (it.moveToFirst()) it.getString(0) else null }
            db.delete("pending_invites", "invite_id=?", arrayOf(inviteId))
            reservation?.let { db.delete("key_reservations", "id=?", arrayOf(it)) }
        }
    }

    fun consume(inviteId: String, pairingSecret: String, pairedUserId: String): ByteArray {
        val secret = Encoding.decodeBase64Url(pairingSecret)
        require(secret.size == 32 && Limits.validUserId(pairedUserId))
        return database.transaction<ByteArray> { db ->
            val (expiresAt, used, hash, existingUser, torAuthPrivate, reservationId) = db.rawQuery(
                "SELECT expires_at, used, secret_hash, paired_user_id, tor_auth_private, reservation_id FROM pending_invites WHERE invite_id=?",
                arrayOf(inviteId)
            ).use {
                check(it.moveToFirst()) { "Unknown invite" }
                InviteState(
                    it.getLong(0),
                    it.getInt(1),
                    it.getBlob(2),
                    if (it.isNull(3)) null else it.getString(3),
                    it.getBlob(4),
                    it.getString(5)
                )
            }
            check(expiresAt > System.currentTimeMillis()) { "Invite expired" }
            check(Encoding.constantTimeEquals(hash, Encoding.sha256(secret))) { "Invalid pairing secret" }
            if (used == 1) {
                // Re-importing a link whose pairing never completed used to fail here, so the same
                // link could never be retried. The same peer consuming it again is safe: the access
                // key has not changed, and the pairing handshake is repeated.
                check(existingUser == pairedUserId) { "That invite was already used for another contact." }
                torAuthPrivate
            } else {
                val values = ContentValues().apply { put("used", 1); put("paired_user_id", pairedUserId) }
                db.update("pending_invites", values, "invite_id=?", arrayOf(inviteId))
                db.delete("key_reservations", "id=?", arrayOf(reservationId))
                torAuthPrivate
            }
        }
    }

    /** The user id an invite was consumed for, or null when it is unused or unknown. */
    fun consumedBy(inviteId: String): String? = database.read { db ->
        db.rawQuery(
            "SELECT paired_user_id FROM pending_invites WHERE invite_id=? AND used=1",
            arrayOf(inviteId)
        ).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun releaseInvite(inviteId: String) {
        database.write { db ->
            val values = ContentValues().apply {
                put("used", 0)
                putNull("paired_user_id")
            }
            db.update("pending_invites", values, "invite_id=? AND used=1", arrayOf(inviteId))
        }
    }

    fun toSignalBundle(card: ContactCard): PreKeyBundle =
        PreKeyBundle(
            card.registrationId,
            Limits.DEVICE_ID,
            card.preKeyId,
            card.preKeyPublic?.let { ECPublicKey(Encoding.decodeBase64Url(it)) },
            card.signedPreKeyId,
            ECPublicKey(Encoding.decodeBase64Url(card.signedPreKeyPublic)),
            Encoding.decodeBase64Url(card.signedPreKeySignature),
            org.signal.libsignal.protocol.IdentityKey(Encoding.decodeBase64Url(card.identityKey)),
            card.kyberPreKeyId,
            KEMPublicKey(Encoding.decodeBase64Url(card.kyberPreKeyPublic)),
            Encoding.decodeBase64Url(card.kyberPreKeySignature)
        )

    fun encode(invite: SignedInvite): String =
        CanonicalJson.json.encodeToString(SignedInvite.serializer(), invite)

    fun decode(encoded: String): SignedInvite {
        require(encoded.length <= 32 * 1024)
        val invite = CanonicalJson.json.decodeFromString(SignedInvite.serializer(), encoded)
        validate(invite)
        return invite
    }

    /**
     * Best-effort read of the sender's name and expiry so a confirmation prompt can tell the user
     * what they are about to accept. Performs no signature or limit validation and never throws;
     * [decode] stays the only authority when the invite is actually imported.
     */
    fun preview(encoded: String): InvitePreview? {
        if (encoded.length > 32 * 1024) return null
        return runCatching {
            val invite = CanonicalJson.json.decodeFromString(SignedInvite.serializer(), encoded)
            InvitePreview(
                displayName = invite.payload.card.displayName,
                userId = invite.payload.card.userId,
                onionAddress = invite.payload.card.onionAddress,
                expiresAt = invite.payload.expiresAt,
                expired = invite.payload.expiresAt <= System.currentTimeMillis()
            )
        }.getOrNull()
    }

    fun validate(invite: SignedInvite) {
        val payload = invite.payload
        require(payload.version == Limits.PROTOCOL_VERSION && payload.type == SignedInvitePayloadType)
        UUID.fromString(payload.inviteId)
        if (payload.expiresAt <= System.currentTimeMillis()) {
            throw IllegalArgumentException(
                "This invite expired. Ask ${payload.card.displayName} to send a new link."
            )
        }
        require(payload.expiresAt - payload.createdAt in 60_000..7 * 24 * 60 * 60 * 1000L)
        require(payload.createdAt <= System.currentTimeMillis() + Limits.MAX_CLOCK_SKEW_MILLIS)
        ContactRepository.validateCard(payload.card)
        require(Encoding.decodeBase64Url(payload.pairingSecret).size == 32)
        require(Encoding.decodeBase32(payload.torClientAuthPrivate).size == 32)
        val signature = Encoding.decodeBase64Url(invite.signature)
        check(VeilCrypto.verify(
            Signing.inviteBytes(invite.copy(signature = "")),
            signature,
            Encoding.decodeBase64Url(payload.card.signingKey)
        )) { "Invalid invite signature" }
    }

    private data class InviteState(
        val expiresAt: Long,
        val used: Int,
        val secretHash: ByteArray,
        val pairedUserId: String?,
        val torAuthPrivate: ByteArray,
        val reservationId: String
    )

    @Serializable
    data class PairingLocalState(
        val card: ContactCard,
        val torAuthPrivate: String,
        val inboundAuthKey: String
    )

    companion object {
        private const val SignedInvitePayloadType = "contact_invite"
        private const val KEY_PENDING_INVITE = "pending_invite_v1"
        private const val KEY_PAIRING_LOCAL = "pairing_local_v1"
        private const val KEY_PAIRING_STARTED = "pairing_started_v1"
        private const val KEY_RESPONSE_CARD = "pairing_response_card_v1"
    }
}
