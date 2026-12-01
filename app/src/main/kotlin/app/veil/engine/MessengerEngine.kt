package app.veil.engine

import android.content.Context
import android.net.Uri
import app.veil.crypto.SignalSessionManager
import app.veil.crypto.VeilCrypto
import app.veil.data.ContactRecord
import app.veil.data.ContactRepository
import app.veil.data.GroupRecord
import app.veil.data.GroupRepository
import app.veil.data.IdentityRepository
import app.veil.data.InviteManager
import app.veil.data.MediaChunkReader
import app.veil.data.MediaRepository
import app.veil.data.MediaSender
import app.veil.data.MessageRecord
import app.veil.data.MessageRepository

import app.veil.data.SignalStore
import app.veil.log.VeilLog
import app.veil.net.PeerTransport
import app.veil.net.TorClientAuth
import app.veil.notifications.NotificationPresenter
import app.veil.protocol.AckPayload
import app.veil.protocol.CanonicalJson
import app.veil.protocol.ChatPayload
import app.veil.protocol.ContactCard
import app.veil.protocol.Encoding
import app.veil.protocol.Envelope
import app.veil.protocol.GroupPlaintext
import app.veil.protocol.Limits
import app.veil.protocol.MediaChunkPayload
import app.veil.protocol.MediaCompletePayload
import app.veil.protocol.MediaMetaPayload
import app.veil.protocol.PairingRequestPayload
import app.veil.protocol.ReactionPayload
import app.veil.protocol.SignedInvite
import app.veil.protocol.Signing
import app.veil.protocol.WireFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MessengerEngine(
    private val context: Context,
    private val identityRepo: IdentityRepository,
    private val contactRepo: ContactRepository,
    private val messageRepo: MessageRepository,
    private val groupRepo: GroupRepository,
    private val mediaRepo: MediaRepository,
    private val inviteManager: InviteManager,
    private val sessionManager: SignalSessionManager,
    private val store: SignalStore,
    private val peerTransport: PeerTransport,
    private val authStore: TorClientAuth,
    private val notificationPresenter: NotificationPresenter,
    private val attachmentSender: MediaSender,
    private val preKeys: app.veil.data.PreKeyManager
) : HandlerContext {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val featureRegistry = FeatureRegistry()
    private val pendingAcks = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val outgoingMutex = Mutex()
    private val unknownPreKeyTimes = ArrayDeque<Long>()
    private val outgoingScope = object : HandlerContext.OutgoingScope {
        override suspend fun send(
            userId: String,
            type: String,
            payload: JsonObject,
            messageId: String,
            counter: Long?
        ): Boolean = sendEnvelopeUnlocked(userId, type, payload, messageId, counter)

        override suspend fun send(envelope: Envelope): Boolean = sendEnvelopeUnlocked(envelope)
    }
    private val status = MutableStateFlow(EngineStatus())
    private var pairingSilenceReported = false
    override val identity: IdentityRepository get() = identityRepo
    override val contacts: ContactRepository get() = contactRepo
    override val messages: MessageRepository get() = messageRepo
    override val groups: GroupRepository get() = groupRepo
    override val media: MediaRepository get() = mediaRepo
    override val invites: InviteManager get() = inviteManager
    override val sessions: SignalSessionManager get() = sessionManager
    override val transport: PeerTransport get() = peerTransport
    override val clientAuth: TorClientAuth get() = authStore
    override val notifications: NotificationPresenter get() = notificationPresenter
    override val registry: FeatureRegistry get() = featureRegistry

    val state: StateFlow<EngineStatus> = status.asStateFlow()

    init {
        featureRegistry.register(PairingHandler(this) { encoded -> importInvite(encoded) })
        featureRegistry.register(DirectHandler(this))
        featureRegistry.register(MediaHandler(this))
        featureRegistry.register(GroupHandler(
            this, store,
            { id, delivered -> pendingAcks.remove(id)?.complete(delivered) },
            { id, ack ->
                if (ack == null) pendingAcks.remove(id) else pendingAcks[id] = ack
            }
        ))
    }

    fun start() {
        if (status.value.running) return
        if (!scope.isActive) scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        identity.requireIdentity()
        media.cleanupStaleTransfers()
        cleanupExpiredInvites()
        status.value = EngineStatus(
            running = true,
            tor = "starting",
            torProgress = status.value.torProgress,
            torSummary = status.value.torSummary
        )
        transport.listener = ::receive
        transport.start()
        VeilLog.i(
            VeilLog.ENGINE,
            "engine started; connecting to ${contacts.contacts.value.size} known contacts"
        )
        contacts.contacts.value.forEach { transport.connect(it.card()) }
        scope.launch { resumePairing() }
        scope.launch { maintainConnections() }
        scope.launch {
            transport.states.collect { peers -> status.value = status.value.copy(peers = peers) }
        }
    }

    fun stop() {
        if (!status.value.running) return
        VeilLog.i(VeilLog.ENGINE, "engine stopped")
        status.value = status.value.copy(running = false, tor = "off", peers = emptyMap())
        transport.stop()
        pendingAcks.values.forEach { it.complete(false) }
        pendingAcks.clear()
        scope.cancel()
    }

    fun setTorState(tor: String, onionAddress: String?) {
        VeilLog.i(
            VeilLog.ENGINE,
            "tor state $tor; onion ${VeilLog.onion(onionAddress)}"
        )
        status.value = status.value.copy(
            tor = tor,
            onionAddress = onionAddress,
            lastError = null,
            torProgress = if (tor == "on") 100 else status.value.torProgress,
            torSummary = if (tor == "on") "Connected" else status.value.torSummary
        )
        if (tor == "on" && status.value.running) {
            val address = onionAddress
            if (address == null) {
                VeilLog.e(VeilLog.ENGINE, "Tor reported connected without an onion address")
                return
            }
            // Neither the identity write nor a single contact reconnect may take the engine down:
            // the caller is usually the service, whose failure path stops Tor altogether.
            runCatching { identity.setOnionAddress(address) }
                .onFailure { VeilLog.e(VeilLog.ENGINE, "could not store the onion address", it) }
            contacts.contacts.value.forEach { contact ->
                runCatching { transport.connect(contact.card()) }
                    .onFailure {
                        VeilLog.w(
                            VeilLog.ENGINE,
                            "could not connect to ${VeilLog.onion(contact.onionAddress)}",
                            it
                        )
                    }
            }
            scope.launch { resumePairing() }
        }
    }

    /** Bootstrap progress reported while Tor is still coming up, before the engine starts. */
    fun setTorProgress(progress: Int, summary: String?) {
        if (status.value.tor == "on" || progress >= 100) return
        if (status.value.torProgress == progress && status.value.torSummary == summary) return
        status.value = status.value.copy(torProgress = progress, torSummary = summary)
    }

    override fun reportError(message: String) {
        VeilLog.e(VeilLog.ENGINE, "error reported: $message")
        status.value = status.value.copy(lastError = message)
    }

    suspend fun createInvite(): String = withContext(Dispatchers.IO) {
        if (status.value.tor != "on") {
            VeilLog.w(
                VeilLog.ENGINE,
                "invite refused: engine reports tor=${status.value.tor}, running=${status.value.running}, " +
                    "progress=${status.value.torProgress}"
            )
        }
        require(status.value.tor == "on") { "Tor is not connected" }
        cleanupExpiredInvites()
        val invite = invites.create()
        // No client-authorization file is written for our own onion service: the invitee installs
        // the key it needs, while a second entry for one address in our own ClientOnionAuthDir makes
        // tor refuse to start the next time Veil launches.
        VeilLog.i(
            VeilLog.ENGINE,
            "invite ${invite.payload.inviteId.take(8)} created; expires ${invite.payload.expiresAt}"
        )
        invites.encode(invite)
    }

    /**
     * Connects and waits for the socket to come up. Sending straight after [PeerTransport.connect]
     * raced the asynchronous dial, so a pairing request reported "not delivered" while the socket
     * appeared moments later and the frame was never written.
     */
    private suspend fun connectAndWait(card: ContactCard, timeoutMs: Long = 20_000): Boolean {
        transport.connect(card)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (transport.isConnected(card.userId)) return true
            delay(250)
        }
        return transport.isConnected(card.userId)
    }

    suspend fun importInvite(encoded: String) = withContext(Dispatchers.IO) {
        if (status.value.tor != "on") {
            VeilLog.w(
                VeilLog.ENGINE,
                "import refused: engine reports tor=${status.value.tor}, running=${status.value.running}"
            )
        }
        require(status.value.tor == "on") { "Tor is not connected" }
        cleanupExpiredInvites()
        val invite = invites.decode(encoded)
        val remoteId = invite.payload.card.userId
        VeilLog.i(
            VeilLog.ENGINE,
            "invite decoded for ${VeilLog.onion(invite.payload.card.onionAddress)}"
        )
        // A pairing that never completed used to block every later invite forever. Abandon it when
        // it is old, or when the user is importing a different person's invite, instead of refusing.
        val pending = invites.pendingInvite()
        if (pending != null || invites.pairingLocal() != null) {
            val differentPerson = pending != null && pending.payload.card.userId != remoteId
            if (differentPerson || pairingIsStale()) {
                VeilLog.w(
                    VeilLog.ENGINE,
                    if (differentPerson) "abandoning a pairing for a different contact"
                    else "abandoning a pairing that never completed"
                )
                cancelPairing()
            } else {
                throw IllegalStateException(
                    "A pairing with this contact is already in progress. Cancel it and try again."
                )
            }
        }
        require(contacts.get(remoteId) == null) { "This contact is already paired" }
        invites.savePending(encoded)
        pairingSilenceReported = false
        var inboundKey: String? = null
        try {
            clientAuth.install(
                invite.payload.card.onionAddress,
                Encoding.decodeBase32(invite.payload.torClientAuthPrivate),
                "out:$remoteId"
            )
            val (_, torPrivate) = VeilCrypto.torClientAuthKeyPair()
            inboundKey = "in:$remoteId"
            clientAuth.install(identity.requireIdentity().onionAddress!!, torPrivate, inboundKey)
            val card = invites.createLocalCard()
            invites.savePairingLocal(
                InviteManager.PairingLocalState(card, Encoding.base32(torPrivate), inboundKey)
            )
            sessions.initiate(invite.payload.card)
            VeilLog.i(VeilLog.ENGINE, "session prepared for invite; connecting to invitee onion")
            connectAndWait(invite.payload.card)
            val payload = PairingRequestPayload(
                invite.payload.inviteId,
                invite.payload.pairingSecret,
                Encoding.base32(torPrivate),
                card
            )
            val sent = send(
                remoteId,
                Envelope.TYPE_PAIRING_REQUEST,
                Signing.payload(payload, PairingRequestPayload.serializer())
            )
            if (sent) {
                VeilLog.i(VeilLog.ENGINE, "pairing request sent; waiting for the peer to answer")
            } else {
                VeilLog.w(
                    VeilLog.ENGINE,
                    "pairing request could not be delivered now; it is retried while the invite is open"
                )
            }
        } catch (error: Exception) {
            VeilLog.e(VeilLog.ENGINE, "could not start pairing", error)
            runCatching { clientAuth.revoke("out:$remoteId") }
            inboundKey?.let { runCatching { clientAuth.revoke(it) } }
            invites.clearPending()
            invites.clearPairingLocal()
            store.deleteUnknownState(remoteId)
            throw error
        }
    }

    suspend fun sendText(contactId: String, body: String): Boolean = withContext(Dispatchers.IO) {
        val contact = contacts.require(contactId)
        require(contact.verified) { "Verify this contact before sending" }
        require(transport.isConnected(contactId)) { "Contact is offline" }
        MessageRepository.validateBody(body)
        val conversationId = app.veil.data.ConversationRecord.directId(contactId)
        val payload = ChatPayload(conversationId, body)
        withOutgoingLock { scope ->
            val counter = messages.nextOutgoingCounter(identity.requireIdentity().userId, conversationId)
            val messageId = UUID.randomUUID().toString()
            messages.insertOutgoing(conversationId, identity.requireIdentity().userId, body, counter, messageId)
            val sent = scope.send(
                contactId, Envelope.TYPE_CHAT, Signing.payload(payload, ChatPayload.serializer()), messageId, counter
            )
            if (!sent) messages.markFailed(messageId)
            sent
        }
    }

    suspend fun sendReaction(contactId: String, targetMessageId: String, emoji: String): Boolean = withContext(Dispatchers.IO) {
        val contact = contacts.require(contactId)
        require(contact.verified && transport.isConnected(contactId))
        require(messages.messages(app.veil.data.ConversationRecord.directId(contactId)).value.any { it.id == targetMessageId })
        val payload = ReactionPayload(targetMessageId, emoji, app.veil.data.ConversationRecord.directId(contactId))
        send(contactId, Envelope.TYPE_REACTION, Signing.payload(payload, ReactionPayload.serializer()))
    }

    suspend fun sendMedia(contactId: String, uri: Uri, caption: String): Boolean = withContext(Dispatchers.IO) {
        val contact = contacts.require(contactId)
        require(contact.verified && transport.isConnected(contactId)) { "Contact is offline" }
        val prepared = attachmentSender.prepare(
            uri, app.veil.data.ConversationRecord.directId(contactId), caption, identity.requireIdentity().userId
        )
        val localId = identity.requireIdentity().userId
        val messageId = UUID.randomUUID().toString()
        val metaPayload = Signing.payload(prepared.meta, MediaMetaPayload.serializer())
        val metaSent = withOutgoingLock { scope ->
            val counter = messages.nextOutgoingCounter(localId, prepared.meta.conversationId)
            messages.insertOutgoing(prepared.meta.conversationId, localId, caption, counter, messageId, allowBlank = true)
            media.attachToMessage(messageId, prepared.meta.attachmentId)
            scope.send(contactId, Envelope.TYPE_MEDIA_META, metaPayload, messageId, counter)
        }
        if (!metaSent) {
            messages.markFailed(messageId); media.markFailed(prepared.meta.attachmentId); return@withContext false
        }
        val reader = MediaChunkReader(prepared)
        try {
            for (index in 0 until reader.chunkCount) {
                val payload = MediaChunkPayload(prepared.meta.attachmentId, index, Encoding.base64Url(reader.read(index)))
                if (!send(
                        contactId, Envelope.TYPE_MEDIA_CHUNK,
                        Signing.payload(payload, MediaChunkPayload.serializer())
                    )) {
                    messages.markFailed(messageId); media.markFailed(prepared.meta.attachmentId); return@withContext false
                }
            }
        } finally {
            reader.close()
        }
        val complete = MediaCompletePayload(prepared.meta.attachmentId)
        val sent = send(
            contactId, Envelope.TYPE_MEDIA_COMPLETE,
            Signing.payload(complete, MediaCompletePayload.serializer())
        )
        if (!sent) { messages.markFailed(messageId); media.markFailed(prepared.meta.attachmentId) }
        sent
    }

    suspend fun createGroup(name: String, contactIds: List<String>) = withContext(Dispatchers.IO) {
        require(contactIds.distinct().size in 1..Limits.MAX_GROUP_MEMBERS - 1)
        val selected = contactIds.map(contacts::require)
        groupHandler.create(name, selected)
    }

    suspend fun sendGroupText(groupId: String, body: String): Boolean = withContext(Dispatchers.IO) {
        val group = groups.require(groupId)
        require(group.state == GroupRecord.ACTIVE)
        MessageRepository.validateBody(body)
        val messageId = UUID.randomUUID().toString()
        val result = groupHandler.send(groupId, GroupPlaintext.TYPE_GROUP_CHAT, Signing.payload(
            ChatPayload(groupId, body), ChatPayload.serializer()
        ), messageId, expectAck = true)
        messages.insertOutgoing(groupId, identity.requireIdentity().userId, body, result.counter, messageId)
        if (!result.delivered) messages.markFailed(messageId)
        result.delivered
    }

    suspend fun sendGroupReaction(groupId: String, targetMessageId: String, emoji: String): Boolean = withContext(Dispatchers.IO) {
        val group = groups.require(groupId)
        require(group.state == GroupRecord.ACTIVE)
        require(messages.messages(groupId).value.any { it.id == targetMessageId })
        groupHandler.send(groupId, GroupPlaintext.TYPE_GROUP_REACTION, Signing.payload(
            ReactionPayload(targetMessageId, emoji), ReactionPayload.serializer()
        ), expectAck = false).delivered
    }

    suspend fun sendGroupMedia(groupId: String, uri: Uri, caption: String): Boolean = withContext(Dispatchers.IO) {
        val group = groups.require(groupId)
        require(group.state == GroupRecord.ACTIVE)
        val prepared = attachmentSender.prepare(uri, groupId, caption, identity.requireIdentity().userId)
        val localId = identity.requireIdentity().userId
        val messageId = UUID.randomUUID().toString()
        val metaResult = groupHandler.send(groupId, GroupPlaintext.TYPE_GROUP_MEDIA_META,
            Signing.payload(prepared.meta, MediaMetaPayload.serializer()), messageId, expectAck = true)
        messages.insertOutgoing(groupId, localId, caption, metaResult.counter, messageId, allowBlank = true)
        media.attachToMessage(messageId, prepared.meta.attachmentId)
        if (!metaResult.delivered) {
            messages.markFailed(messageId); media.markFailed(prepared.meta.attachmentId); return@withContext false
        }
        val reader = MediaChunkReader(prepared)
        try {
            for (index in 0 until reader.chunkCount) {
                val payload = MediaChunkPayload(prepared.meta.attachmentId, index, Encoding.base64Url(reader.read(index)))
                if (!groupHandler.send(groupId, GroupPlaintext.TYPE_GROUP_MEDIA_CHUNK,
                        Signing.payload(payload, MediaChunkPayload.serializer()), expectAck = false).delivered) {
                    messages.markFailed(messageId); media.markFailed(prepared.meta.attachmentId); return@withContext false
                }
            }
        } finally { reader.close() }
        val sent = groupHandler.send(groupId, GroupPlaintext.TYPE_GROUP_MEDIA_COMPLETE,
            Signing.payload(MediaCompletePayload(prepared.meta.attachmentId), MediaCompletePayload.serializer()), expectAck = true).delivered
        if (!sent) { messages.markFailed(messageId); media.markFailed(prepared.meta.attachmentId) }
        sent
    }

    suspend fun leaveGroup(groupId: String): Boolean = withContext(Dispatchers.IO) {
        val group = groups.require(groupId)
        val payload = app.veil.protocol.GroupLeavePayload(groupId, group.epoch)
        try {
            send(group.ownerId, Envelope.TYPE_GROUP_LEAVE, Signing.payload(payload, app.veil.protocol.GroupLeavePayload.serializer()))
        } finally {
            groupHandler.leaveLocally(groupId)
        }
    }

    fun verifyContact(contactId: String) = contacts.markVerified(contactId)

    fun deleteContact(contactId: String) {
        val contact = contacts.get(contactId) ?: return
        transport.disconnect(contactId)
        clientAuth.revoke(contact.torAuthKey)
        clientAuth.revoke(contact.inboundAuthKey)
        contacts.delete(contactId)
        notifications.cancelConversation(app.veil.data.ConversationRecord.directId(contactId))
    }

    private suspend fun receive(senderId: String, frame: WireFrame.Decoded) {
        var failing = "frame"
        try {
            require(Limits.validUserId(senderId) && Encoding.base64Url(frame.senderId) == senderId)
            val unknown = contacts.get(senderId) == null
            if (unknown && frame.kind == app.veil.protocol.WireFrame.PREKEY) {
                require(tryAcquireUnknownPreKey()) { "Unknown prekey rate limit" }
            }
            val plaintext = sessions.decrypt(senderId, frame)
            require(plaintext.size <= Limits.MAX_FRAME_BYTES)
            val envelope = CanonicalJson.json.decodeFromString(Envelope.serializer(), String(plaintext, Charsets.UTF_8))
            failing = envelope.type
            require(envelope.senderId == senderId && envelope.isValid(System.currentTimeMillis()))
            verifyEnvelopeSignature(envelope)
            require(envelope.scope == scopeFor(envelope.type, envelope.payload, identity.requireIdentity().userId))
            val handler = registry.handler(envelope.type) ?: error("Unsupported message type")
            handler.handle(envelope)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // A handler that fails used to disconnect without a trace, so a peer that refused a
            // pairing looked identical to one that was offline.
            VeilLog.e(VeilLog.ENGINE, "inbound $failing from ${VeilLog.onion(senderId)} failed", error)
            if (contacts.get(senderId) == null) {
                store.deleteUnknownState(senderId)
                preKeys.ensureSupply()
            }
            transport.disconnect(senderId)
        }
    }

    private fun verifyEnvelopeSignature(envelope: Envelope) {
        val publicKey = when (envelope.type) {
            Envelope.TYPE_PAIRING_REQUEST -> {
                val payload = CanonicalJson.json.decodeFromJsonElement(PairingRequestPayload.serializer(), envelope.payload)
                ContactRepository.validateCard(payload.card)
                require(payload.card.userId == envelope.senderId)
                Encoding.decodeBase64Url(payload.card.signingKey)
            }
            Envelope.TYPE_PAIRING_ACCEPT, Envelope.TYPE_PAIRING_REJECT -> {
                val pending = invites.pendingInvite() ?: error("No pending pairing")
                require(pending.payload.card.userId == envelope.senderId)
                Encoding.decodeBase64Url(pending.payload.card.signingKey)
            }
            else -> contacts.require(envelope.senderId).signingKey
        }
        val signature = Encoding.decodeBase64Url(envelope.signature)
        check(VeilCrypto.verify(Signing.envelopeBytes(envelope.copy(signature = "")), signature, publicKey)) {
            "Invalid envelope signature"
        }
    }

    override suspend fun send(userId: String, type: String, payload: JsonObject, messageId: String): Boolean =
        withOutgoingLock { it.send(userId, type, payload, messageId) }

    override suspend fun send(envelope: Envelope): Boolean =
        withOutgoingLock { it.send(envelope) }

    private suspend fun sendEnvelopeUnlocked(
        userId: String,
        type: String,
        payload: JsonObject,
        messageId: String = UUID.randomUUID().toString(),
        counter: Long? = null
    ): Boolean {
        val local = identity.requireIdentity()
        val scope = scopeFor(type, payload, userId)
        val allocatedCounter = counter ?: messages.nextOutgoingCounter(local.userId, scope)
        val timestamp = System.currentTimeMillis()
        val unsigned = Envelope(
            version = Limits.PROTOCOL_VERSION,
            type = type,
            senderId = local.userId,
            messageId = messageId,
            counter = allocatedCounter,
            scope = scope,
            timestamp = timestamp,
            payload = payload,
            signature = ""
        )
        val envelope = unsigned.copy(signature = Encoding.base64Url(
            VeilCrypto.sign(Signing.envelopeBytes(unsigned), local.signingSecret)
        ))
        val encrypted = sessions.encrypt(userId, CanonicalJson.json.encodeToString(Envelope.serializer(), envelope).toByteArray())
        return transport.send(userId, encrypted.kind, encrypted.ciphertext)
    }

    private suspend fun sendEnvelopeUnlocked(envelope: Envelope): Boolean = sendEnvelopeUnlocked(
        envelope.senderId, envelope.type, envelope.payload, envelope.messageId, envelope.counter
    )

    private fun scopeFor(type: String, payload: JsonObject, targetUserId: String): String = when (type) {
        Envelope.TYPE_CHAT, Envelope.TYPE_ACK, Envelope.TYPE_MEDIA_META, Envelope.TYPE_REACTION ->
            (payload.getValue("conversationId") as JsonPrimitive).content
        Envelope.TYPE_MEDIA_CHUNK, Envelope.TYPE_MEDIA_COMPLETE -> "media:$targetUserId"
        Envelope.TYPE_GROUP_INVITE, Envelope.TYPE_GROUP_KEYS, Envelope.TYPE_GROUP_READY,
        Envelope.TYPE_GROUP_COMMIT, Envelope.TYPE_GROUP_LEAVE, Envelope.TYPE_GROUP_REMOVED ->
            "group:${(payload.getValue("groupId") as JsonPrimitive).content}"
        Envelope.TYPE_GROUP_RELAY -> "relay:${(payload.getValue("groupId") as JsonPrimitive).content}"
        Envelope.TYPE_GROUP_RELAY_ACK -> "relay-ack:$targetUserId"
        Envelope.TYPE_PAIRING_REQUEST, Envelope.TYPE_PAIRING_ACCEPT, Envelope.TYPE_PAIRING_REJECT -> "pairing"
        Envelope.TYPE_PING, Envelope.TYPE_PONG -> "control:$targetUserId"
        else -> error("Unsupported message scope")
    }

    override fun acceptControl(envelope: Envelope): Boolean =
        messages.acceptControl(envelope.senderId, envelope.scope, envelope.counter)
    override suspend fun <T> withOutgoingLock(block: suspend (HandlerContext.OutgoingScope) -> T): T =
        outgoingMutex.withLock { block(outgoingScope) }
    override fun disconnect(userId: String) = transport.disconnect(userId)

    private fun tryAcquireUnknownPreKey(): Boolean = synchronized(unknownPreKeyTimes) {
        val cutoff = System.currentTimeMillis() - 60_000L
        while (unknownPreKeyTimes.isNotEmpty() && unknownPreKeyTimes.first() < cutoff) {
            unknownPreKeyTimes.removeFirst()
        }
        if (unknownPreKeyTimes.size >= 10) return false
        unknownPreKeyTimes.addLast(System.currentTimeMillis())
        true
    }

    private fun cleanupExpiredInvites() {
        invites.expiredInvites().forEach { inviteId ->
            clientAuth.revoke("in:invite:$inviteId")
            invites.deleteInvite(inviteId)
        }
        invites.expiredPendingInvite()?.let { expired ->
            val local = invites.pairingLocal()
            if (local != null) {
                clientAuth.revoke("out:${expired.payload.card.userId}")
                clientAuth.revoke(local.inboundAuthKey)
            }
            invites.clearPending()
            invites.clearPairingLocal()
            store.deleteUnknownState(expired.payload.card.userId)
        }
    }

    /** True when a pairing attempt has been open longer than it can plausibly need. */
    private fun pairingIsStale(): Boolean {
        val started = invites.pairingStartedAt() ?: return true
        return System.currentTimeMillis() - started > PAIRING_STALE_MS
    }

    suspend fun pairingInProgress(): Boolean = withContext(Dispatchers.IO) {
        invites.pendingInvite() != null || invites.pairingLocal() != null
    }

    /**
     * Drops a pairing attempt and everything it installed. Safe to call when nothing is pending; the
     * invite used for the attempt stays consumed, so a new link is needed after cancelling.
     */
    suspend fun cancelPairing() = withContext(Dispatchers.IO) {
        val pending = invites.pendingInvite()
        val local = invites.pairingLocal()
        val remoteId = pending?.payload?.card?.userId
        runCatching { invites.clearPending() }
        runCatching { invites.clearPairingLocal() }
        runCatching { invites.clearPairingStartedAt() }
        remoteId?.let { id ->
            runCatching { clientAuth.revoke("out:$id") }
            local?.let { runCatching { clientAuth.revoke(it.inboundAuthKey) } }
            runCatching { store.deleteUnknownState(id) }
        }
        pairingSilenceReported = false
        VeilLog.i(VeilLog.ENGINE, "pairing attempt cancelled")
    }

    private suspend fun resumePairing() {
        val pending = invites.pendingInvite() ?: return
        val local = invites.pairingLocal() ?: return
        reportPairingSilence(pending)
        if (contacts.get(pending.payload.card.userId) != null) {
            invites.clearPending(); invites.clearPairingLocal(); return
        }
        if (pairingIsStale()) {
            VeilLog.w(VeilLog.ENGINE, "pairing attempt expired after retrying for minutes")
            cancelPairing()
            return
        }
        runCatching {
            if (!sessions.hasSession(pending.payload.card.userId)) sessions.initiate(pending.payload.card)
            connectAndWait(pending.payload.card)
            val payload = PairingRequestPayload(
                pending.payload.inviteId, pending.payload.pairingSecret,
                Encoding.base32(Encoding.decodeBase32(local.torAuthPrivate)), local.card
            )
            send(pending.payload.card.userId, Envelope.TYPE_PAIRING_REQUEST,
                Signing.payload(payload, PairingRequestPayload.serializer()))
        }.onFailure {
            VeilLog.w(VeilLog.ENGINE, "pairing retry could not reach the peer yet", it)
        }
    }

    /**
     * A peer on an older build (or one that cannot answer) never said anything, so the screen sat on
     * "waiting" with no explanation. Say so once, while the retries continue.
     */
    private fun reportPairingSilence(pending: SignedInvite) {
        if (pairingSilenceReported) return
        val started = invites.pairingStartedAt() ?: return
        val waited = System.currentTimeMillis() - started
        if (waited < PAIRING_NO_ANSWER_MS) return
        pairingSilenceReported = true
        val name = pending.payload.card.displayName
        VeilLog.w(VeilLog.ENGINE, "no pairing answer from the peer after ${waited / 1000}s")
        reportError(
            "No answer from $name after ${waited / 1000} seconds. Their Veil may be an older " +
                "version, or the link is no longer usable — ask for a new link."
        )
    }

    private suspend fun maintainConnections() {
        while (scope.isActive && status.value.running) {
            delay(15_000)
            if (status.value.tor != "on") continue
            runCatching { cleanupExpiredInvites() }
            resumePairing()
            contacts.contacts.value.filterNot { transport.isConnected(it.userId) }.forEach { transport.connect(it.card()) }
            contacts.contacts.value.filter { transport.isConnected(it.userId) }.forEach { contact ->
                runCatching {
                    send(contact.userId, Envelope.TYPE_PING, kotlinx.serialization.json.JsonObject(emptyMap()))
                }
            }
        }
    }

    private val groupHandler: GroupHandler
        get() = featureRegistry.handler(Envelope.TYPE_GROUP_INVITE) as GroupHandler

    private companion object {
        /** How long a pairing attempt stays open before it is abandoned. */
        const val PAIRING_STALE_MS = 3 * 60_000L

        /** How long to retry before telling the user that the other device is not answering. */
        const val PAIRING_NO_ANSWER_MS = 75_000L
    }
}
