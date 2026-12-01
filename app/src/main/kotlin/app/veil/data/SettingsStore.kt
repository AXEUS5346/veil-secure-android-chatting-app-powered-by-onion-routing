package app.veil.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Appearance { System, Light, Dark }

/**
 * Single owner of user-facing settings. Replaces the raw SharedPreferences access that was
 * previously spread across the UI, notification, service and boot-receiver layers.
 *
 * Synchronous properties serve imperative readers (notifications, the boot receiver); the
 * `*Flow` views drive recomposition in Compose.
 */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    init {
        // Boot restart used to be an implicit side effect of the service being alive. Adopt the
        // legacy value once so upgrading installs keep their behaviour, then own the key outright.
        if (!prefs.contains(KEY_BOOT_RESTART)) {
            val legacy = prefs.getBoolean(KEY_LEGACY_SERVICE_ENABLED, false)
            prefs.edit { putBoolean(KEY_BOOT_RESTART, legacy) }
        }
    }

    private val _appearance = MutableStateFlow(readStoredAppearance())
    private val _notificationPreview = MutableStateFlow(prefs.getBoolean(KEY_NOTIFICATION_PREVIEW, false))
    private val _bootRestart = MutableStateFlow(prefs.getBoolean(KEY_BOOT_RESTART, false))
    private val _torAutoConnect = MutableStateFlow(prefs.getBoolean(KEY_TOR_AUTO_CONNECT, true))

    val appearanceFlow: StateFlow<Appearance> = _appearance.asStateFlow()
    val notificationPreviewFlow: StateFlow<Boolean> = _notificationPreview.asStateFlow()
    val bootRestartFlow: StateFlow<Boolean> = _bootRestart.asStateFlow()
    val torAutoConnectFlow: StateFlow<Boolean> = _torAutoConnect.asStateFlow()

    var appearance: Appearance
        get() = _appearance.value
        set(value) {
            prefs.edit { putString(KEY_APPEARANCE, value.name) }
            _appearance.value = value
        }

    var notificationPreview: Boolean
        get() = _notificationPreview.value
        set(value) {
            prefs.edit { putBoolean(KEY_NOTIFICATION_PREVIEW, value) }
            _notificationPreview.value = value
        }

    var bootRestart: Boolean
        get() = _bootRestart.value
        set(value) {
            prefs.edit { putBoolean(KEY_BOOT_RESTART, value) }
            _bootRestart.value = value
        }

    /** Guards the one-time POST_NOTIFICATIONS prompt so returning Home does not re-fire it. */
    var notificationPromptAsked: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATION_PROMPT_ASKED, false)
        set(value) {
            prefs.edit { putBoolean(KEY_NOTIFICATION_PROMPT_ASKED, value) }
        }

    /** Connects to Tor when Veil is opened, without waiting for the user to tap Connect. */
    var torAutoConnect: Boolean
        get() = _torAutoConnect.value
        set(value) {
            prefs.edit { putBoolean(KEY_TOR_AUTO_CONNECT, value) }
            _torAutoConnect.value = value
        }

    private fun readStoredAppearance(): Appearance =
        prefs.getString(KEY_APPEARANCE, null)
            ?.let { stored -> runCatching { Appearance.valueOf(stored) }.getOrNull() }
            ?: Appearance.System

    companion object {
        private const val FILE = "veil_settings"
        private const val KEY_NOTIFICATION_PREVIEW = "notification_preview"
        private const val KEY_BOOT_RESTART = "boot_restart"
        private const val KEY_APPEARANCE = "appearance"
        private const val KEY_NOTIFICATION_PROMPT_ASKED = "notification_prompt_asked"
        private const val KEY_TOR_AUTO_CONNECT = "tor_auto_connect"
        private const val KEY_LEGACY_SERVICE_ENABLED = "service_enabled"
    }
}
