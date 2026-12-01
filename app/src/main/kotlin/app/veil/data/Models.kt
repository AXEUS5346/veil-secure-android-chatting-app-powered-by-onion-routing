package app.veil.data

import app.veil.protocol.ContactCard
import app.veil.protocol.Encoding
import app.veil.protocol.GroupMember
import app.veil.protocol.Limits
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignalProtocolAddress
import java.util.UUID

data class LocalIdentity(
    val userId: String,
    val displayName: String,
    val signalIdentity: IdentityKeyPair,
    val signingPublic: ByteArray,
    val signingSecret: ByteArray,
    val registrationId: Int,
    val createdAt: Long,
    val onionAddress: String?
) {
    fun signalAddress() = SignalProtocolAddress(userId, Limits.DEVICE_ID)
}

data class ContactRecord(
    val userId: String,
    val displayName: String,
    val onionAddress: String,
    val identityKey: IdentityKey,
    val signingKey: ByteArray,
    val registrationId: Int,
    val signedPreKeyId: Int,
    val signedPreKeyPublic: ByteArray,
    val signedPreKeySignature: ByteArray,
    val kyberPreKeyId: Int,
    val kyberPreKeyPublic: ByteArray,
    val kyberPreKeySignature: ByteArray,
    val preKeyId: Int,
    val preKeyPublic: ByteArray?,
    val torAuthPrivate: ByteArray,
    val torAuthKey: String,
    val inboundAuthKey: String,
    val verified: Boolean,
    val createdAt: Long
) {
    fun card() = ContactCard(
        userId = userId,
        displayName = displayName,
        onionAddress = onionAddress,
        identityKey = Encoding.base64Url(identityKey.serialize()),
        signingKey = Encoding.base64Url(signingKey),
        registrationId = registrationId,
        signedPreKeyId = signedPreKeyId,
        signedPreKeyPublic = Encoding.base64Url(signedPreKeyPublic),
        signedPreKeySignature = Encoding.base64Url(signedPreKeySignature),
        kyberPreKeyId = kyberPreKeyId,
        kyberPreKeyPublic = Encoding.base64Url(kyberPreKeyPublic),
        kyberPreKeySignature = Encoding.base64Url(kyberPreKeySignature),
        preKeyId = preKeyId,
        preKeyPublic = preKeyPublic?.let(Encoding::base64Url)
    )

    fun groupMember() = GroupMember(
        userId, displayName, Encoding.base64Url(identityKey.serialize()), Encoding.base64Url(signingKey)
    )

    fun signalAddress() = SignalProtocolAddress(userId, Limits.DEVICE_ID)
}

data class ConversationRecord(
    val id: String,
    val type: String,
    val title: String,
    val updatedAt: Long,
    val archived: Boolean
) {
    companion object {
        const val DIRECT = "direct"
        const val GROUP = "group"
        fun directId(userId: String) = "direct:$userId"
    }
}

data class MessageRecord(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val counter: Long,
    val timestamp: Long,
    val receivedAt: Long,
    val body: String,
    val outgoing: Boolean,
    val status: String
) {
    companion object {
        const val SENT = "sent"
        const val DELIVERED = "delivered"
        const val FAILED = "failed"
    }
}

data class GroupRecord(
    val id: String,
    val name: String,
    val ownerId: String,
    val epoch: Int,
    val state: String,
    val createdAt: Long,
    val members: List<GroupMember>
) {
    companion object {
        const val PENDING = "pending"
        const val ACTIVE = "active"
    }
}

data class AttachmentRecord(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val mimeType: String,
    val size: Long,
    val sha256: String,
    val mediaKey: ByteArray,
    val fileName: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val status: String,
    val receivedChunks: Int,
    val createdAt: Long
) {
    companion object {
        const val RECEIVING = "receiving"
        const val READY = "ready"
        const val FAILED = "failed"
        fun newId(): String = UUID.randomUUID().toString()
    }
}

data class ReactionRecord(
    val messageId: String,
    val senderId: String,
    val emoji: String,
    val createdAt: Long
)

/** Unvalidated summary of an incoming invite, for the confirmation prompt only. */
data class InvitePreview(
    val displayName: String,
    val userId: String,
    val onionAddress: String,
    val expiresAt: Long,
    val expired: Boolean
)
