package app.veil.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.veil.VeilApplication
import app.veil.data.Appearance
import app.veil.log.VeilLog
import app.veil.protocol.InviteLink
import app.veil.service.VeilService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data object Contacts : Screen
    data object Invite : Screen
    data object AddContact : Screen
    data object NewGroup : Screen
    data class Chat(val conversationId: String) : Screen
    data class VerifyContact(val contactId: String) : Screen
    data object ImportInvite : Screen
    data class Settings(val section: SettingsSection = SettingsSection.Root) : Screen
}

enum class SettingsSection { Root, Profile, Connection, Notifications, Appearance, Privacy, About }

data class NavigationState(val stack: List<Screen>, val forward: Boolean) {
    val current: Screen get() = stack.last()
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as VeilApplication).container
    private val engine = container.engine
    private val settings = container.settings

    val identity = container.identity.current
    val contacts = container.contacts.contacts
    val conversations = container.messages.conversations
    val groups = container.groups.groups
    val attachments = container.media.attachments
    val reactions = container.media.reactions
    val status = engine.state

    val appearanceFlow = settings.appearanceFlow
    val notificationPreviewFlow = settings.notificationPreviewFlow
    val bootRestartFlow = settings.bootRestartFlow
    val torAutoConnectFlow = settings.torAutoConnectFlow

    // Destination and direction update together so rapid navigation cannot desynchronize the slide.
    private val mutableNavigation = MutableStateFlow(NavigationState(listOf(Screen.Home), true))
    val navigation: StateFlow<NavigationState> = mutableNavigation.asStateFlow()

    private val mutableBusy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = mutableBusy.asStateFlow()
    private val mutableMessage = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = mutableMessage.asStateFlow()
    private val mutableInvite = MutableStateFlow<String?>(null)
    val invite: StateFlow<String?> = mutableInvite.asStateFlow()
    private val mutableInviteExpiresAt = MutableStateFlow<Long?>(null)
    val inviteExpiresAt: StateFlow<Long?> = mutableInviteExpiresAt.asStateFlow()

    private val mutableIncomingInvite = MutableStateFlow<String?>(null)
    /** An invite handed to the app from outside — a `veil://` link or shared text. */
    val incomingInvite: StateFlow<String?> = mutableIncomingInvite.asStateFlow()

    fun receiveInvite(encoded: String) {
        // Stored as it arrived: an external intent must never be able to crash the app or import
        // anything on its own, so parsing waits for the explicit Import tap.
        mutableIncomingInvite.value = encoded.trim().take(32 * 1024)
    }

    /**
     * Accepts what a user actually pastes: the link, a link inside a forwarded message, or the raw
     * signed payload. Returns the payload text unchanged when nothing can be extracted, so the
     * import reports the real parse failure instead of a parse of the wrong thing.
     */
    private fun normalizeInvite(value: String): String {
        val text = value.trim()
        InviteLink.extract(text)?.let { return it }
        require(!text.lowercase(java.util.Locale.ROOT).startsWith("${InviteLink.SCHEME}://")) {
            "That link is not a readable Veil invite. It may be truncated."
        }
        return text.take(32 * 1024)
    }

    fun consumeIncomingInvite() {
        mutableIncomingInvite.value = null
    }

    /** True while a pairing attempt is open; drives the Cancel affordance on the import screens. */
    private val mutablePairingPending = MutableStateFlow(false)
    val pairingPending: StateFlow<Boolean> = mutablePairingPending.asStateFlow()

    private fun refreshPairingState() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            mutablePairingPending.value =
                runCatching { engine.pairingInProgress() }.getOrDefault(false)
        }
    }

    fun cancelPairing() = action {
        engine.cancelPairing()
        mutablePairingPending.value = false
        mutableMessage.value = "Pairing cancelled. Ask for a fresh invite link."
    }

    /** Contact this device is waiting to see after importing an invite, so its chat can be opened. */
    private val awaitingContact = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            identity.collect { if (it == null) mutableNavigation.value = NavigationState(listOf(Screen.Home), false) }
        }
        // Pairing finishes whenever the peer answers, which may be minutes later, so this waits for
        // the contact instead of polling a fixed window after the import.
        viewModelScope.launch {
            contacts.collect { completePendingPairing() }
        }
        refreshPairingState()
    }

    fun navigate(screen: Screen) {
        if (screen is Screen.Chat) ensureDirectConversation(screen.conversationId)
        if (screen is Screen.AddContact) refreshPairingState()
        mutableNavigation.update { current ->
            if (current.current == screen) current else NavigationState(current.stack + screen, true)
        }
    }

    fun goBack() {
        // Leaving the invite screen discards the link: invites are single use, so the next visit
        // must mint a fresh one instead of handing out the link already shared.
        if (mutableNavigation.value.current == Screen.Invite) {
            mutableInvite.value = null
            mutableInviteExpiresAt.value = null
        }
        mutableNavigation.update { current ->
            if (current.stack.size > 1) NavigationState(current.stack.dropLast(1), false) else current
        }
    }

    /** Collapse the stack to Home plus [screen]; used once an action has completed. */
    private fun returnTo(screen: Screen) {
        mutableNavigation.value = NavigationState(listOf(Screen.Home, screen).distinct(), false)
    }

    fun openConversation(conversationId: String) {
        ensureDirectConversation(conversationId)
        mutableNavigation.value = NavigationState(listOf(Screen.Home, Screen.Chat(conversationId)), true)
    }

    /** Marks which transcript is on screen so its notifications can be suppressed and dismissed. */
    fun setActiveConversation(conversationId: String) {
        container.activeConversation.enter(conversationId)
        container.notifications.cancelConversation(conversationId)
    }

    fun clearActiveConversation(conversationId: String) {
        container.activeConversation.leave(conversationId)
    }

    private fun ensureDirectConversation(conversationId: String) {
        if (!conversationId.startsWith("direct:")) return
        val contactId = conversationId.removePrefix("direct:")
        container.contacts.get(contactId)?.let { container.messages.ensureDirectConversation(it) }
    }

    fun consumeMessage() {
        mutableMessage.value = null
    }

    /** Non-fatal confirmation for UI actions that do not run through [action]. */
    fun reportCopied() {
        mutableMessage.value = "Invite link copied. It grants Tor access — share it carefully."
    }

    fun setAppearance(value: Appearance) {
        settings.appearance = value
    }

    fun setNotificationPreview(value: Boolean) {
        settings.notificationPreview = value
    }

    fun setBootRestart(value: Boolean) {
        settings.bootRestart = value
    }

    fun setTorAutoConnect(value: Boolean) {
        settings.torAutoConnect = value
    }

    private val autoConnectAttempted = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Opens the Tor connection when Veil is launched, so the user does not have to press Connect.
     * Runs at most once per launch: a deliberate disconnect later in the session is respected.
     */
    fun autoConnectOnLaunch() {
        if (!settings.torAutoConnect) return
        if (identity.value == null) return
        if (status.value.tor != "off") return
        if (!autoConnectAttempted.compareAndSet(false, true)) return
        startTor()
    }

    val notificationPromptAsked: Boolean get() = settings.notificationPromptAsked

    fun markNotificationPromptAsked() {
        settings.notificationPromptAsked = true
    }

    fun createIdentity(name: String) = action {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { container.createIdentity(name) }
        mutableMessage.value = "Identity created. Connect to Tor to make it reachable."
    }

    fun startTor() {
        VeilService.start(getApplication())
    }

    fun stopTor() {
        VeilService.stop(getApplication())
    }

    fun createInvite() = action {
        awaitTorConnection()
        mintInvite()
        navigate(Screen.Invite)
    }

    /**
     * Mints a fresh link without leaving the invite screen. Invites are single use, so a link that
     * was already shared (or has been sitting on screen) must not be handed out again.
     */
    fun refreshInvite() = action {
        mutableInvite.value = null
        mutableInviteExpiresAt.value = null
        awaitTorConnection()
        mintInvite()
    }

    private suspend fun mintInvite() {
        val encoded = engine.createInvite()
        mutableInvite.value = encoded
        mutableInviteExpiresAt.value = container.invites.preview(encoded)?.expiresAt
    }

    /**
     * Waits for a usable Tor connection before an action that needs the onion service, starting the
     * service when it is down. The engine's cached state can lag the daemon — Android may restart
     * Veil in the background while the user shares a link — and failing instantly inside that window
     * is what made the invite screen report "Tor is not connected" on a second visit.
     */
    private suspend fun awaitTorConnection(timeoutMs: Long = 30_000) {
        if (status.value.tor == "on") return
        VeilLog.i(VeilLog.UI, "action needs Tor; engine reports '${status.value.tor}', waiting")
        startTor()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = status.value
            if (state.tor == "on") {
                VeilLog.i(VeilLog.UI, "Tor is connected, continuing")
                return
            }
            if (!state.running && state.lastError != null) break
            delay(200)
        }
        VeilLog.w(VeilLog.UI, "Tor did not connect in time; engine reports '${status.value.tor}'")
        throw IllegalStateException("Tor is not connected. Open Home and reconnect, then try again.")
    }

    fun importInvite(encoded: String) = action {
        val payload = normalizeInvite(encoded)
        val preview = runCatching { invitePreview(payload) }.getOrNull()
        awaitTorConnection()
        engine.importInvite(payload)
        mutableIncomingInvite.value = null
        returnTo(Screen.Contacts)
        preview?.let {
            awaitingContact.value = it.userId
            mutableMessage.value = "Connecting to ${it.displayName}…"
            VeilLog.i(VeilLog.UI, "waiting for pairing with ${it.displayName} to complete")
            // The peer may answer before the import call returns, so check the current list too.
            completePendingPairing()
        }
        refreshPairingState()
    }

    /**
     * Opens the conversation of the contact this device is waiting for, or reports it in the
     * snackbar when the user has already moved on to another screen.
     */
    private fun completePendingPairing() {
        val waiting = awaitingContact.value ?: return
        val contact = contacts.value.firstOrNull { it.userId == waiting } ?: return
        awaitingContact.value = null
        VeilLog.i(VeilLog.UI, "pairing complete; opening ${contact.displayName}")
        if (mutableNavigation.value.current == Screen.Contacts) {
            openConversation("direct:${contact.userId}")
        } else {
            mutableMessage.value = "${contact.displayName} is now in your contacts."
        }
    }

    fun verifyContact(contactId: String) = action {
        engine.verifyContact(contactId)
        mutableMessage.value = "Contact verified."
        returnTo(Screen.Contacts)
    }

    fun sendText(conversationId: String, body: String) = action {
        val sent = if (conversationId.startsWith("direct:")) {
            engine.sendText(conversationId.removePrefix("direct:"), body)
        } else {
            engine.sendGroupText(conversationId, body)
        }
        if (!sent) mutableMessage.value = "Message was not delivered. Online-only mode does not queue it."
    }

    fun sendMedia(conversationId: String, uri: Uri, caption: String) = action {
        val sent = if (conversationId.startsWith("direct:")) {
            engine.sendMedia(conversationId.removePrefix("direct:"), uri, caption)
        } else {
            engine.sendGroupMedia(conversationId, uri, caption)
        }
        if (!sent) mutableMessage.value = "Attachment was not delivered."
    }

    fun react(conversationId: String, messageId: String, emoji: String) = viewModelScope.launch {
        runCatching {
            if (conversationId.startsWith("direct:")) {
                engine.sendReaction(conversationId.removePrefix("direct:"), messageId, emoji)
            } else {
                engine.sendGroupReaction(conversationId, messageId, emoji)
            }
        }.onFailure { mutableMessage.value = "Reaction was not sent." }
    }

    fun createGroup(name: String, contactIds: List<String>) = action {
        engine.createGroup(name, contactIds)
        mutableMessage.value = "Group created. Waiting for members to finish secure setup."
        returnTo(Screen.Home)
    }

    fun leaveGroup(groupId: String) = action {
        val sent = engine.leaveGroup(groupId)
        mutableMessage.value = if (sent) {
            "Group left."
        } else {
            "Group left locally, but the owner could not be notified."
        }
        returnTo(Screen.Home)
    }

    fun deleteContact(contactId: String) = action {
        engine.deleteContact(contactId)
        mutableMessage.value = "Contact and Tor access removed."
    }

    fun messages(conversationId: String) = container.messages.messages(conversationId)
    fun contact(contactId: String) = container.contacts.get(contactId)
    fun group(groupId: String) = container.groups.get(groupId)

    /** Unvalidated sender details for the confirmation prompt; null when unreadable. */
    fun invitePreview(encoded: String) =
        runCatching { container.invites.preview(normalizeInvite(encoded)) }.getOrNull()
    fun attachment(messageId: String) = container.media.attachmentForMessage(messageId)
    fun decryptImage(attachmentId: String): ByteArray? = container.media.decryptImage(attachmentId)
    fun openMedia(attachmentId: String) = container.media.open(attachmentId)
    fun safetyNumber(contactId: String): String {
        val local = container.identity.requireIdentity()
        val remote = container.contacts.require(contactId)
        return app.veil.crypto.SafetyNumber.forContact(local, remote)
    }

    private fun action(block: suspend () -> Unit) {
        // Claim the flag before launching: setting it inside the coroutine let two taps start two
        // actions, because neither had flipped the flag when the second one was handled.
        if (!mutableBusy.compareAndSet(expect = false, update = true)) {
            VeilLog.w(VeilLog.UI, "action dropped: another is still running")
            return
        }
        viewModelScope.launch {
            try {
                block()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                VeilLog.e(VeilLog.UI, "action failed", error)
                mutableMessage.value = error.message ?: "Action failed"
            } finally {
                mutableBusy.value = false
            }
        }
    }

}
