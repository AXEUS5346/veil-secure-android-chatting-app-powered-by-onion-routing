package app.veil.engine

import app.veil.crypto.VeilCrypto
import app.veil.data.AttachmentRecord
import app.veil.data.ContactRecord
import app.veil.data.GroupRecord
import app.veil.protocol.CanonicalJson
import app.veil.protocol.Encoding
import app.veil.protocol.Envelope
import app.veil.protocol.GroupCommitPayload
import app.veil.protocol.GroupInvitePayload
import app.veil.protocol.GroupKeysPayload
import app.veil.protocol.GroupLeavePayload
import app.veil.protocol.GroupMember
import app.veil.protocol.GroupPlaintext
import app.veil.protocol.GroupReadyPayload
import app.veil.protocol.GroupRelayAckPayload
import app.veil.protocol.GroupRelayPayload
import app.veil.protocol.GroupRemovedPayload
import app.veil.protocol.ChatPayload
import app.veil.protocol.MediaChunkPayload
import app.veil.protocol.MediaCompletePayload
import app.veil.protocol.MediaMetaPayload
import app.veil.protocol.ReactionPayload
import app.veil.protocol.Signing
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.GroupCipher
import org.signal.libsignal.protocol.groups.GroupSessionBuilder
import org.signal.libsignal.protocol.message.SenderKeyDistributionMessage
import org.signal.libsignal.protocol.message.SenderKeyMessage
import kotlinx.coroutines.CompletableDeferred
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.UUID

class GroupHandler(
    private val context: HandlerContext,
    private val store: app.veil.data.SignalStore,
    private val relayAck: (String, Boolean) -> Unit,
    private val registerAck: (String, kotlinx.coroutines.CompletableDeferred<Boolean>?) -> Unit
) : FeatureHandler {
    override val types = setOf(
        Envelope.TYPE_GROUP_INVITE, Envelope.TYPE_GROUP_KEYS, Envelope.TYPE_GROUP_READY,
        Envelope.TYPE_GROUP_COMMIT, Envelope.TYPE_GROUP_RELAY, Envelope.TYPE_GROUP_RELAY_ACK,
        Envelope.TYPE_GROUP_LEAVE, Envelope.TYPE_GROUP_REMOVED
    )

    override suspend fun handle(envelope: Envelope) {
        when (envelope.type) {
            Envelope.TYPE_GROUP_INVITE -> handleInvite(envelope)
            Envelope.TYPE_GROUP_KEYS -> handleKeys(envelope)
            Envelope.TYPE_GROUP_READY -> handleReady(envelope)
            Envelope.TYPE_GROUP_COMMIT -> handleCommit(envelope)
            Envelope.TYPE_GROUP_RELAY -> handleRelay(envelope)
            Envelope.TYPE_GROUP_RELAY_ACK -> handleRelayAck(envelope)
            Envelope.TYPE_GROUP_LEAVE -> handleLeave(envelope)
            Envelope.TYPE_GROUP_REMOVED -> handleRemoved(envelope)
        }
    }

    suspend fun create(name: String, contacts: List<ContactRecord>) {
        val local = context.identity.requireIdentity()
        require(contacts.size in 1..app.veil.protocol.Limits.MAX_GROUP_MEMBERS - 1)
        require(contacts.all { it.verified && context.transport.isConnected(it.userId) })
        val groupId = UUID.randomUUID().toString()
        val members = buildList {
            add(GroupMember(local.userId, local.displayName, Encoding.base64Url(local.signalIdentity.publicKey.serialize()), Encoding.base64Url(local.signingPublic)))
            addAll(contacts.map { it.groupMember() })
        }
        val distributionId = createSenderKey()
        context.groups.create(groupId, name, local.userId, 1, members)
        context.groups.setDistributionId(groupId, local.userId, distributionId.toString())
        context.messages.ensureGroupConversation(groupId, name)
        val group = context.groups.require(groupId)
        val distribution = GroupSessionBuilder(store).create(local.signalAddress(), distributionId)
        contacts.forEach { contact ->
            context.sendSigned(contact.userId, Envelope.TYPE_GROUP_INVITE, Signing.payload(
                GroupInvitePayload(groupId, name, local.userId, 1, group.members), GroupInvitePayload.serializer()
            ))
            sendSealedKey(group, contact.groupMember(), distribution, contact.userId)
        }
    }

    suspend fun send(
        groupId: String,
        type: String,
        payload: kotlinx.serialization.json.JsonObject,
        messageId: String = UUID.randomUUID().toString(),
        counter: Long? = null,
        expectAck: Boolean = false
    ): SendResult {
        var pendingAck: CompletableDeferred<Boolean>? = null
        var pendingAckId: String? = null
        val result = context.withOutgoingLock { scope ->
            val group = context.groups.require(groupId)
            require(group.state == GroupRecord.ACTIVE && type in GroupPlaintext.SUPPORTED_TYPES)
            val local = context.identity.requireIdentity()
            val member = group.members.first { it.userId == local.userId }
            require(member.distributionId.isNotEmpty())
            val allocatedCounter = counter ?: context.messages.nextOutgoingCounter(local.userId, "group:$groupId")
            val unsigned = GroupPlaintext(
                type = type, groupId = groupId, epoch = group.epoch, senderId = local.userId,
                messageId = messageId, counter = allocatedCounter, timestamp = System.currentTimeMillis(),
                payload = payload, signature = ""
            )
            val plaintext = unsigned.copy(signature = Encoding.base64Url(
                VeilCrypto.sign(Signing.groupBytes(unsigned), local.signingSecret)
            ))
            val cipher = GroupCipher(store, local.signalAddress())
            val encrypted = cipher.encrypt(
                UUID.fromString(member.distributionId),
                CanonicalJson.json.encodeToString(GroupPlaintext.serializer(), plaintext).toByteArray()
            )
            val relay = GroupRelayPayload(
                groupId, group.epoch, local.userId, member.distributionId,
                Encoding.base64Url(encrypted.serialize()), expectAck, forwarded = false
            )
            val outerId = UUID.randomUUID().toString()
            if (group.ownerId == local.userId) {
                val recipients = group.members.filter { it.userId != local.userId }
                if (!recipients.all { context.transport.isConnected(it.userId) }) {
                    return@withOutgoingLock SendResult(allocatedCounter, false)
                }
                val sent = recipients.all { recipient ->
                    scope.send(
                        recipient.userId, Envelope.TYPE_GROUP_RELAY,
                        Signing.payload(relay.copy(forwarded = true), GroupRelayPayload.serializer()), outerId
                    )
                }
                SendResult(allocatedCounter, sent)
            } else {
                if (!context.transport.isConnected(group.ownerId)) {
                    return@withOutgoingLock SendResult(allocatedCounter, false)
                }
                if (!expectAck) {
                    val sent = scope.send(
                        group.ownerId, Envelope.TYPE_GROUP_RELAY,
                        Signing.payload(relay, GroupRelayPayload.serializer()), outerId
                    )
                    SendResult(allocatedCounter, sent)
                } else {
                    val ack = CompletableDeferred<Boolean>()
                    registerAck(outerId, ack)
                    pendingAck = ack
                    pendingAckId = outerId
                    val sent = scope.send(
                        group.ownerId, Envelope.TYPE_GROUP_RELAY,
                        Signing.payload(relay, GroupRelayPayload.serializer()), outerId
                    )
                    if (!sent) {
                        registerAck(outerId, null)
                        pendingAck = null
                        pendingAckId = null
                    }
                    SendResult(allocatedCounter, sent)
                }
            }
        }
        val ack = pendingAck ?: return result
        return try {
            result.copy(delivered = kotlinx.coroutines.withTimeout(30_000) { ack.await() })
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            result.copy(delivered = false)
        } finally {
            pendingAckId?.let { registerAck(it, null) }
        }
    }

    data class SendResult(val counter: Long, val delivered: Boolean)

    fun leaveLocally(groupId: String) {
        val group = context.groups.require(groupId)
        purgeGroupSenderKeys(group)
        context.groups.remove(group.id)
        context.notifications.cancelConversation(group.id)
    }

    private suspend fun handleInvite(envelope: Envelope) {
        val owner = context.contacts.require(envelope.senderId)
        require(owner.verified)
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupInvitePayload.serializer(), envelope.payload)
        UUID.fromString(payload.groupId)
        require(payload.ownerId == envelope.senderId && payload.epoch >= 1)
        require(app.veil.protocol.Limits.validDisplayName(payload.name))
        validateMembers(payload.members)
        val localId = context.identity.requireIdentity().userId
        require(payload.members.any { it.userId == localId })
        require(payload.members.any { it.userId == payload.ownerId })
        if (!context.acceptControl(envelope)) return
        val existing = context.groups.get(payload.groupId)
        if (existing != null) {
            require(existing.ownerId == payload.ownerId && existing.name == payload.name)
            require(payload.epoch == existing.epoch + 1)
            require(existing.members.map { it.userId }.toSet() != payload.members.map { it.userId }.toSet())
            context.groups.replaceMembers(existing.id, payload.epoch, payload.members)
        } else {
            require(payload.epoch == 1)
            context.groups.create(payload.groupId, payload.name, payload.ownerId, payload.epoch, payload.members)
            context.messages.ensureGroupConversation(payload.groupId, payload.name)
        }
        val distributionId = createSenderKey()
        context.groups.setDistributionId(payload.groupId, localId, distributionId.toString())
        val group = context.groups.require(payload.groupId)
        val distribution = GroupSessionBuilder(store).create(context.identity.requireIdentity().signalAddress(), distributionId)
        group.members.filter { it.userId != localId }.forEach { member ->
            sendSealedKey(group, member, distribution)
        }
    }

    private suspend fun handleKeys(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupKeysPayload.serializer(), envelope.payload)
        val group = context.groups.require(payload.groupId)
        require(group.state == GroupRecord.PENDING && group.epoch == payload.epoch)
        val sender = group.members.firstOrNull { it.userId == payload.senderId } ?: return
        val recipient = group.members.firstOrNull { it.userId == payload.recipientId } ?: return
        require(sender.userId != recipient.userId)
        if (!context.acceptControl(envelope)) return
        val localId = context.identity.requireIdentity().userId
        if (envelope.senderId == payload.senderId) {
            if (group.ownerId == localId) {
                if (payload.recipientId == localId) {
                    processKey(group, sender, payload)
                    maybeCommit(group.id)
                } else {
                    context.sendSigned(payload.recipientId, Envelope.TYPE_GROUP_KEYS, Signing.payload(
                        payload, GroupKeysPayload.serializer()
                    ))
                }
            } else {
                require(envelope.senderId == group.ownerId && payload.recipientId == localId)
                processKey(group, sender, payload)
                maybeReady(group.id)
            }
        } else {
            require(envelope.senderId == group.ownerId && payload.recipientId == localId)
            processKey(group, sender, payload)
            maybeReady(group.id)
        }
    }

    private suspend fun handleReady(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupReadyPayload.serializer(), envelope.payload)
        val group = context.groups.require(payload.groupId)
        require(group.ownerId == context.identity.requireIdentity().userId)
        require(group.state == GroupRecord.PENDING && group.epoch == payload.epoch)
        require(group.members.any { it.userId == envelope.senderId })
        if (context.acceptControl(envelope)) {
            context.groups.markReady(group.id, group.epoch, envelope.senderId)
            maybeCommit(group.id)
        }
    }

    private suspend fun maybeReady(groupId: String) {
        val group = context.groups.require(groupId)
        val localId = context.identity.requireIdentity().userId
        if (group.state == GroupRecord.PENDING && context.groups.hasAllKeys(group.id, group.epoch, localId)) {
            context.sendSigned(group.ownerId, Envelope.TYPE_GROUP_READY, Signing.payload(
                GroupReadyPayload(group.id, group.epoch), GroupReadyPayload.serializer()
            ))
        }
    }

    private suspend fun maybeCommit(groupId: String) {
        val group = context.groups.require(groupId)
        val localId = context.identity.requireIdentity().userId
        if (group.ownerId != localId || group.state != GroupRecord.PENDING) return
        if (context.groups.hasAllKeys(group.id, group.epoch, localId)) {
            context.groups.markReady(group.id, group.epoch, localId)
        }
        if (!context.groups.isReady(group.id, group.epoch)) return
        context.groups.activate(group.id, group.epoch)
        val active = context.groups.require(group.id)
        group.members.filter { it.userId != localId }.forEach { member ->
            context.sendSigned(member.userId, Envelope.TYPE_GROUP_COMMIT, Signing.payload(
                GroupCommitPayload(active.id, active.name, active.ownerId, active.epoch, active.members),
                GroupCommitPayload.serializer()
            ))
        }
    }

    private suspend fun handleCommit(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupCommitPayload.serializer(), envelope.payload)
        val group = context.groups.require(payload.groupId)
        require(group.ownerId == envelope.senderId && group.ownerId == payload.ownerId)
        require(group.state == GroupRecord.PENDING && group.epoch == payload.epoch)
        require(group.name == payload.name)
        validateMembers(payload.members)
        require(payload.members.map { it.userId }.toSet() == group.members.map { it.userId }.toSet())
        require(payload.members.all { member -> member.distributionId.isNotEmpty() })
        require(payload.members.all { member -> group.members.first { it.userId == member.userId }.distributionId == member.distributionId })
        require(context.groups.hasAllKeys(group.id, group.epoch, context.identity.requireIdentity().userId))
        if (context.acceptControl(envelope)) context.groups.activate(group.id, group.epoch)
    }

    private suspend fun handleRelay(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupRelayPayload.serializer(), envelope.payload)
        val localId = context.identity.requireIdentity().userId
        if (payload.forwarded) {
            val group = context.groups.require(payload.groupId)
            require(group.ownerId == envelope.senderId && group.state == GroupRecord.ACTIVE && group.epoch == payload.epoch)
            require(group.members.any { it.userId == payload.senderId })
            if (payload.senderId == envelope.senderId) {
                receiveGroupPlaintext(group, payload)
            } else if (context.acceptControl(envelope)) {
                receiveGroupPlaintext(group, payload)
            }
            return
        }
        require(envelope.senderId == payload.senderId)
        val group = context.groups.require(payload.groupId)
        require(group.ownerId == localId && group.state == GroupRecord.ACTIVE && group.epoch == payload.epoch)
        val sender = group.members.firstOrNull { it.userId == payload.senderId } ?: return
        require(sender.distributionId == payload.distributionId)
        SenderKeyMessage(Encoding.decodeBase64Url(payload.ciphertext)).verifySignature(
            IdentityKey(Encoding.decodeBase64Url(sender.identityKey)).publicKey
        )
        if (!context.acceptControl(envelope)) return
        val recipients = group.members.filter { it.userId != payload.senderId && it.userId != localId }
        val delivered = recipients.all { context.transport.isConnected(it.userId) } && recipients.all { recipient ->
            context.sendSigned(recipient.userId, Envelope.TYPE_GROUP_RELAY, Signing.payload(
                payload.copy(expectAck = false, forwarded = true), GroupRelayPayload.serializer()
            ))
        }
        if (payload.expectAck) {
            context.sendSigned(payload.senderId, Envelope.TYPE_GROUP_RELAY_ACK, Signing.payload(
                GroupRelayAckPayload(envelope.messageId, delivered), GroupRelayAckPayload.serializer()
            ))
        }
    }

    private suspend fun handleRelayAck(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupRelayAckPayload.serializer(), envelope.payload)
        if (context.acceptControl(envelope)) relayAck(payload.targetMessageId, payload.delivered)
    }

    private suspend fun handleLeave(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupLeavePayload.serializer(), envelope.payload)
        val group = context.groups.require(payload.groupId)
        val localId = context.identity.requireIdentity().userId
        require(group.ownerId == localId && group.state == GroupRecord.ACTIVE && group.epoch == payload.epoch)
        require(group.members.any { it.userId == envelope.senderId && it.userId != localId })
        if (!context.acceptControl(envelope)) return
        val remaining = group.members.filter { it.userId != envelope.senderId }
        if (remaining.size < 2) {
            purgeGroupSenderKeys(group)
            context.groups.remove(group.id)
            context.sendSigned(envelope.senderId, Envelope.TYPE_GROUP_REMOVED, Signing.payload(
                GroupRemovedPayload(group.id, group.epoch + 1, "The group was disbanded"), GroupRemovedPayload.serializer()
            ))
            return
        }
        context.sendSigned(envelope.senderId, Envelope.TYPE_GROUP_REMOVED, Signing.payload(
            GroupRemovedPayload(group.id, group.epoch + 1, "You left the group"), GroupRemovedPayload.serializer()
        ))
        context.groups.replaceMembers(group.id, group.epoch + 1, remaining)
        val pending = context.groups.require(group.id)
        val distribution = GroupSessionBuilder(store).create(context.identity.requireIdentity().signalAddress(), UUID.randomUUID())
        context.groups.setDistributionId(group.id, localId, distribution.distributionId.toString())
        pending.members.filter { it.userId != localId }.forEach { member ->
            context.sendSigned(member.userId, Envelope.TYPE_GROUP_INVITE, Signing.payload(
                GroupInvitePayload(group.id, group.name, localId, group.epoch + 1, pending.members), GroupInvitePayload.serializer()
            ))
            sendSealedKey(pending, member, distribution, member.userId)
        }
    }

    private suspend fun handleRemoved(envelope: Envelope) {
        val payload = CanonicalJson.json.decodeFromJsonElement(GroupRemovedPayload.serializer(), envelope.payload)
        val group = context.groups.get(payload.groupId) ?: return
        require(group.ownerId == envelope.senderId && payload.epoch > group.epoch)
        if (context.acceptControl(envelope)) {
            purgeGroupSenderKeys(group)
            context.groups.remove(group.id)
        }
    }

    private suspend fun receiveGroupPlaintext(group: GroupRecord, relay: GroupRelayPayload) {
        val sender = group.members.firstOrNull { it.userId == relay.senderId } ?: return
        require(sender.distributionId == relay.distributionId)
        val cipher = GroupCipher(store, SignalProtocolAddress(sender.userId, app.veil.protocol.Limits.DEVICE_ID))
        val plaintext = cipher.decrypt(Encoding.decodeBase64Url(relay.ciphertext))
        val message = CanonicalJson.json.decodeFromString(GroupPlaintext.serializer(), String(plaintext, Charsets.UTF_8))
        require(message.version == app.veil.protocol.Limits.PROTOCOL_VERSION && message.type in GroupPlaintext.SUPPORTED_TYPES)
        require(message.counter in 1..Long.MAX_VALUE)
        UUID.fromString(message.messageId)
        require(message.groupId == group.id && message.epoch == group.epoch && message.senderId == sender.userId)
        require(message.timestamp in System.currentTimeMillis() - app.veil.protocol.Limits.MAX_CLOCK_SKEW_MILLIS..
            System.currentTimeMillis() + app.veil.protocol.Limits.MAX_CLOCK_SKEW_MILLIS)
        val signature = Encoding.decodeBase64Url(message.signature)
        check(VeilCrypto.verify(Signing.groupBytes(message.copy(signature = "")), signature, Encoding.decodeBase64Url(sender.signingKey)))
        when (message.type) {
            GroupPlaintext.TYPE_GROUP_CHAT -> receiveChat(group, sender, message)
            GroupPlaintext.TYPE_GROUP_REACTION -> receiveReaction(group, message)
            GroupPlaintext.TYPE_GROUP_MEDIA_META -> receiveMediaMeta(group, sender, message)
            GroupPlaintext.TYPE_GROUP_MEDIA_CHUNK -> receiveMediaChunk(group, sender, message)
            GroupPlaintext.TYPE_GROUP_MEDIA_COMPLETE -> receiveMediaComplete(group, sender, message)
        }
    }

    private suspend fun receiveChat(group: GroupRecord, sender: GroupMember, message: GroupPlaintext) {
        val payload = CanonicalJson.json.decodeFromJsonElement(ChatPayload.serializer(), message.payload)
        require(payload.conversationId == group.id)
        if (context.messages.insertIncoming(
                group.id, sender.userId, message.messageId, message.counter, message.timestamp, payload.body,
                scope = messageScope(group.id)
            )) {
            context.notifications.notifyMessage(
                context.messages.messages(group.id).value.first { it.id == message.messageId }, group.name, sender.displayName, null
            )
        }
    }

    private suspend fun receiveReaction(group: GroupRecord, message: GroupPlaintext) {
        val payload = CanonicalJson.json.decodeFromJsonElement(ReactionPayload.serializer(), message.payload)
        require(context.messages.messages(group.id).value.any { it.id == payload.targetMessageId })
        if (context.messages.acceptControl(message.senderId, "group:${group.id}", message.counter)) {
            context.media.addReaction(payload.targetMessageId, message.senderId, payload.emoji)
        }
    }

    private suspend fun receiveMediaMeta(group: GroupRecord, sender: GroupMember, message: GroupPlaintext) {
        val payload = CanonicalJson.json.decodeFromJsonElement(MediaMetaPayload.serializer(), message.payload)
        require(payload.conversationId == group.id)
        require(context.messages.canAcceptIncoming(sender.userId, "group:${group.id}", message.counter))
        val result = context.media.beginIncoming(payload, sender.userId)
        if (!result.alreadyComplete && context.messages.insertIncoming(
                group.id, sender.userId, message.messageId, message.counter, message.timestamp, payload.caption,
                allowBlank = true, scope = "group:${group.id}"
            )) context.media.attachToMessage(message.messageId, payload.attachmentId)
    }

    private suspend fun receiveMediaChunk(group: GroupRecord, sender: GroupMember, message: GroupPlaintext) {
        val payload = CanonicalJson.json.decodeFromJsonElement(MediaChunkPayload.serializer(), message.payload)
        val attachment = context.media.get(payload.attachmentId) ?: return
        require(attachment.conversationId == group.id)
        require(attachment.senderId == sender.userId)
        if (context.media.appendChunk(
                payload.attachmentId, sender.userId, payload.index, Encoding.decodeBase64Url(payload.data)
            )
        ) {
            context.messages.acceptControl(sender.userId, "group:${group.id}", message.counter)
        }
    }

    private suspend fun receiveMediaComplete(group: GroupRecord, sender: GroupMember, message: GroupPlaintext) {
        val payload = CanonicalJson.json.decodeFromJsonElement(MediaCompletePayload.serializer(), message.payload)
        val attachment = context.media.get(payload.attachmentId) ?: return
        require(attachment.conversationId == group.id)
        require(attachment.senderId == sender.userId)
        if (context.media.complete(payload.attachmentId) &&
            context.messages.acceptControl(sender.userId, "group:${group.id}", message.counter)
        ) {
            val record = context.messages.messages(group.id).value.firstOrNull { context.media.attachmentForMessage(it.id)?.id == attachment.id }
            if (record != null) context.notifications.notifyMessage(record, group.name, sender.displayName, attachment)
        }
    }

    private fun messageScope(groupId: String) = "group:$groupId"

    private fun purgeGroupSenderKeys(group: GroupRecord) {
        group.members.forEach { member ->
            if (member.distributionId.isNotEmpty()) {
                store.deleteSenderKey(
                    SignalProtocolAddress(member.userId, app.veil.protocol.Limits.DEVICE_ID),
                    UUID.fromString(member.distributionId)
                )
            }
        }
    }

    private fun createSenderKey(): UUID = UUID.randomUUID()

    private fun processKey(group: GroupRecord, sender: GroupMember, payload: GroupKeysPayload) {
        UUID.fromString(payload.distributionId)
        val local = context.identity.requireIdentity()
        val aad = associatedData(group.id, group.epoch, sender.userId, local.userId)
        val opened = local.signalIdentity.privateKey.open(Encoding.decodeBase64Url(payload.sealedKey), INFO, aad)
        val distribution = SenderKeyDistributionMessage(opened)
        require(distribution.distributionId.toString() == payload.distributionId)
        require(distribution.signatureKey == IdentityKey(Encoding.decodeBase64Url(sender.identityKey)).publicKey)
        GroupSessionBuilder(store).process(SignalProtocolAddress(sender.userId, app.veil.protocol.Limits.DEVICE_ID), distribution)
        context.groups.setDistributionId(group.id, sender.userId, payload.distributionId)
    }

    private suspend fun sendSealedKey(
        group: GroupRecord,
        recipient: GroupMember,
        distribution: SenderKeyDistributionMessage,
        destinationId: String = group.ownerId
    ) {
        val local = context.identity.requireIdentity()
        val aad = associatedData(group.id, group.epoch, local.userId, recipient.userId)
        val sealed = ECPublicKey(Encoding.decodeBase64Url(recipient.identityKey)).seal(distribution.serialize(), INFO, aad)
        context.sendSigned(destinationId, Envelope.TYPE_GROUP_KEYS, Signing.payload(
            GroupKeysPayload(group.id, group.epoch, local.userId, recipient.userId, distribution.distributionId.toString(), Encoding.base64Url(sealed)),
            GroupKeysPayload.serializer()
        ))
    }

    private fun validateMembers(members: List<GroupMember>) {
        require(members.size in 2..app.veil.protocol.Limits.MAX_GROUP_MEMBERS)
        require(members.map { it.userId }.toSet().size == members.size)
        members.forEach {
            require(app.veil.protocol.Limits.validUserId(it.userId) && app.veil.protocol.Limits.validDisplayName(it.displayName))
            val identity = Encoding.decodeBase64Url(it.identityKey)
            val signing = Encoding.decodeBase64Url(it.signingKey)
            require(identity.size == 33 && signing.size == 32)
            require(it.userId == Encoding.userId(identity)) { "Group member identity mismatch" }
            if (it.distributionId.isNotEmpty()) UUID.fromString(it.distributionId)
            context.contacts.get(it.userId)?.let { known ->
                require(known.identityKey.serialize().contentEquals(identity)) { "Known contact identity mismatch" }
                require(known.signingKey.contentEquals(signing)) { "Known contact signing key mismatch" }
            }
        }
    }

    companion object {
        private val INFO = "veil-group-sender-key-v1".toByteArray(Charsets.UTF_8)

        fun associatedData(groupId: String, epoch: Int, senderId: String, recipientId: String): ByteArray {
            UUID.fromString(groupId)
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                val uuid = UUID.fromString(groupId)
                output.writeLong(uuid.mostSignificantBits)
                output.writeLong(uuid.leastSignificantBits)
                output.writeInt(epoch)
                output.write(Encoding.decodeBase64Url(senderId))
                output.write(Encoding.decodeBase64Url(recipientId))
            }
            return bytes.toByteArray()
        }
    }
}
