package app.veil.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.util.UUID

@Serializable
data class ContactCard(
    val version: Int = Limits.PROTOCOL_VERSION,
    val userId: String,
    val displayName: String,
    val onionAddress: String,
    val identityKey: String,
    val signingKey: String,
    val registrationId: Int,
    val signedPreKeyId: Int,
    val signedPreKeyPublic: String,
    val signedPreKeySignature: String,
    val kyberPreKeyId: Int,
    val kyberPreKeyPublic: String,
    val kyberPreKeySignature: String,
    val preKeyId: Int,
    val preKeyPublic: String? = null,
    val identitySignature: String = ""
)

@Serializable
data class InvitePayload(
    val version: Int = Limits.PROTOCOL_VERSION,
    val type: String = "contact_invite",
    val inviteId: String,
    val expiresAt: Long,
    val createdAt: Long,
    val pairingSecret: String,
    val torClientAuthPrivate: String,
    val card: ContactCard
)

@Serializable
data class SignedInvite(val payload: InvitePayload, val signature: String)

@Serializable
data class Envelope(
    val version: Int = Limits.PROTOCOL_VERSION,
    val type: String,
    val senderId: String,
    val messageId: String,
    val counter: Long,
    val scope: String,
    val timestamp: Long,
    val payload: JsonObject,
    val signature: String = ""
) {
    fun isValid(now: Long): Boolean =
        version == Limits.PROTOCOL_VERSION &&
            Limits.validUserId(senderId) &&
            type in SUPPORTED_TYPES &&
            counter in 1..Long.MAX_VALUE &&
            scope.length in 1..128 && scope.all { it.isLetterOrDigit() || it in ":_-" } &&
            timestamp in now - Limits.MAX_CLOCK_SKEW_MILLIS..now + Limits.MAX_CLOCK_SKEW_MILLIS &&
            runCatching { UUID.fromString(messageId) }.isSuccess

    companion object {
        const val TYPE_PAIRING_REQUEST = "pairing_request"
        const val TYPE_PAIRING_ACCEPT = "pairing_accept"
        const val TYPE_PAIRING_REJECT = "pairing_reject"
        const val TYPE_CHAT = "chat"
        const val TYPE_ACK = "ack"
        const val TYPE_PING = "ping"
        const val TYPE_PONG = "pong"
        const val TYPE_GROUP_INVITE = "group_invite"
        const val TYPE_GROUP_KEYS = "group_keys"
        const val TYPE_GROUP_READY = "group_ready"
        const val TYPE_GROUP_COMMIT = "group_commit"
        const val TYPE_GROUP_RELAY = "group_relay"
        const val TYPE_GROUP_LEAVE = "group_leave"
        const val TYPE_GROUP_REMOVED = "group_removed"
        const val TYPE_GROUP_RELAY_ACK = "group_relay_ack"
        const val TYPE_MEDIA_META = "media_meta"
        const val TYPE_MEDIA_CHUNK = "media_chunk"
        const val TYPE_MEDIA_COMPLETE = "media_complete"
        const val TYPE_REACTION = "reaction"
        const val TYPE_CONTACT_INVITE = "contact_invite"

        val SUPPORTED_TYPES = setOf(
            TYPE_PAIRING_REQUEST, TYPE_PAIRING_ACCEPT, TYPE_CHAT, TYPE_ACK, TYPE_PING, TYPE_PONG,
            TYPE_GROUP_INVITE, TYPE_GROUP_KEYS, TYPE_GROUP_READY, TYPE_GROUP_COMMIT,
            TYPE_GROUP_RELAY, TYPE_GROUP_LEAVE, TYPE_GROUP_REMOVED, TYPE_GROUP_RELAY_ACK,
            TYPE_MEDIA_META, TYPE_MEDIA_CHUNK, TYPE_MEDIA_COMPLETE, TYPE_REACTION
        )
    }
}

@Serializable
data class PairingRequestPayload(
    val inviteId: String,
    val pairingSecret: String,
    val torClientAuthPrivate: String,
    val card: ContactCard
)

@Serializable
data class PairingAcceptPayload(val card: ContactCard)

/**
 * Sent when the answering device cannot accept a pairing request. Without it the caller had no way
 * to learn why nothing happened and retried until the attempt timed out.
 */
@Serializable
data class PairingRejectPayload(val code: String)

@Serializable
data class ChatPayload(val conversationId: String, val body: String)

@Serializable
data class AckPayload(val targetMessageId: String, val conversationId: String)

@Serializable
data class GroupMember(
    val userId: String,
    val displayName: String,
    val identityKey: String,
    val signingKey: String,
    val distributionId: String = ""
)

@Serializable
data class GroupInvitePayload(
    val groupId: String,
    val name: String,
    val ownerId: String,
    val epoch: Int,
    val members: List<GroupMember>
)

@Serializable
data class GroupKeysPayload(
    val groupId: String,
    val epoch: Int,
    val senderId: String,
    val recipientId: String,
    val distributionId: String,
    val sealedKey: String
)

@Serializable
data class GroupReadyPayload(val groupId: String, val epoch: Int)

@Serializable
data class GroupCommitPayload(
    val groupId: String,
    val name: String,
    val ownerId: String,
    val epoch: Int,
    val members: List<GroupMember>
)

@Serializable
data class GroupRelayPayload(
    val groupId: String,
    val epoch: Int,
    val senderId: String,
    val distributionId: String,
    val ciphertext: String,
    val expectAck: Boolean = false,
    val forwarded: Boolean = false
)

@Serializable
data class GroupRelayAckPayload(val targetMessageId: String, val delivered: Boolean)

@Serializable
data class GroupLeavePayload(val groupId: String, val epoch: Int)

@Serializable
data class GroupRemovedPayload(val groupId: String, val epoch: Int, val reason: String)

@Serializable
data class GroupPlaintext(
    val version: Int = Limits.PROTOCOL_VERSION,
    val type: String,
    val groupId: String,
    val epoch: Int,
    val senderId: String,
    val messageId: String,
    val counter: Long,
    val timestamp: Long,
    val payload: JsonObject,
    val signature: String = ""
) {
    companion object {
        const val TYPE_GROUP_CHAT = "group_chat"
        const val TYPE_GROUP_REACTION = "group_reaction"
        const val TYPE_GROUP_MEDIA_META = "group_media_meta"
        const val TYPE_GROUP_MEDIA_CHUNK = "group_media_chunk"
        const val TYPE_GROUP_MEDIA_COMPLETE = "group_media_complete"
        val SUPPORTED_TYPES = setOf(
            TYPE_GROUP_CHAT, TYPE_GROUP_REACTION, TYPE_GROUP_MEDIA_META,
            TYPE_GROUP_MEDIA_CHUNK, TYPE_GROUP_MEDIA_COMPLETE
        )
    }
}

@Serializable
data class MediaMetaPayload(
    val attachmentId: String,
    val conversationId: String,
    val mimeType: String,
    val size: Long,
    val sha256: String,
    val mediaKey: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationMillis: Long = 0,
    val caption: String = ""
)

@Serializable
data class MediaChunkPayload(
    val attachmentId: String,
    val index: Int,
    val data: String
)

@Serializable
data class MediaCompletePayload(val attachmentId: String)

@Serializable
data class ReactionPayload(val targetMessageId: String, val emoji: String, val conversationId: String = "")

@Serializable
data class PublicPreKeyBundle(
    val registrationId: Int,
    val deviceId: Int = Limits.DEVICE_ID,
    val signedPreKeyId: Int,
    val signedPreKeyPublic: String,
    val signedPreKeySignature: String,
    val kyberPreKeyId: Int,
    val kyberPreKeyPublic: String,
    val kyberPreKeySignature: String,
    val preKeyId: Int,
    val preKeyPublic: String?
)
