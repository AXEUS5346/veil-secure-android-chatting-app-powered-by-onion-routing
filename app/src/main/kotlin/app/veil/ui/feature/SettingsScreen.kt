package app.veil.ui.feature

import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.BuildConfig
import app.veil.data.Appearance
import app.veil.ui.ChatViewModel
import app.veil.ui.Screen
import app.veil.ui.SettingsSection
import app.veil.ui.widget.Monogram
import app.veil.ui.widget.ScreenTopBar

@Composable
fun SettingsScreen(section: SettingsSection, viewModel: ChatViewModel) {
    SettingsScaffold(title = section.title(), onBack = viewModel::goBack) {
        when (section) {
            SettingsSection.Root -> SettingsRoot(viewModel)
            SettingsSection.Profile -> SettingsProfile(viewModel)
            SettingsSection.Connection -> SettingsConnection(viewModel)
            SettingsSection.Notifications -> SettingsNotifications(viewModel)
            SettingsSection.Appearance -> SettingsAppearance(viewModel)
            SettingsSection.Privacy -> SettingsPrivacy(viewModel)
            SettingsSection.About -> SettingsAbout()
        }
    }
}

private fun SettingsSection.title(): String = when (this) {
    SettingsSection.Root -> "Settings"
    SettingsSection.Profile -> "Profile"
    SettingsSection.Connection -> "Connection"
    SettingsSection.Notifications -> "Notifications"
    SettingsSection.Appearance -> "Appearance"
    SettingsSection.Privacy -> "Privacy & security"
    SettingsSection.About -> "About"
}

// --------------------------------------------------------------------------- layout

@Composable
private fun SettingsScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenTopBar(title, onBack = onBack)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) { content() }
    }
}

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp)
    )
}

@Composable
private fun SettingsNavRow(title: String, summary: String? = null, onClick: () -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            summary?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    summary: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    Row(
        Modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            summary?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun SettingsInfoRow(
    title: String,
    value: String,
    monospace: Boolean = false,
    copyable: Boolean = false
) {
    val clipboard = LocalClipboardManager.current
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    Row(
        Modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                fontWeight = if (monospace) FontWeight.Normal else FontWeight.Medium
            )
        }
        if (copyable) {
            IconButton(onClick = { clipboard.setText(AnnotatedString(value)) }) {
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = "Copy $title",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingsRadioRow(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun SettingsNote(text: String, error: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
    )
}

// --------------------------------------------------------------------------- pages

@Composable
private fun SettingsRoot(viewModel: ChatViewModel) {
    val identity by viewModel.identity.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val appearance by viewModel.appearanceFlow.collectAsStateWithLifecycle()

    SettingsNavRow("Profile", identity?.displayName ?: "No identity") {
        viewModel.navigate(Screen.Settings(SettingsSection.Profile))
    }
    SettingsNavRow("Connection", connectionSummary(status.tor)) {
        viewModel.navigate(Screen.Settings(SettingsSection.Connection))
    }
    SettingsNavRow("Notifications", "Alerts and lock-screen previews") {
        viewModel.navigate(Screen.Settings(SettingsSection.Notifications))
    }
    SettingsNavRow("Appearance", appearance.label()) {
        viewModel.navigate(Screen.Settings(SettingsSection.Appearance))
    }
    SettingsNavRow("Privacy & security", "Encryption, screenshots, backups") {
        viewModel.navigate(Screen.Settings(SettingsSection.Privacy))
    }
    SettingsNavRow("About", "Version and build") {
        viewModel.navigate(Screen.Settings(SettingsSection.About))
    }
}

private fun connectionSummary(tor: String): String = when (tor) {
    "on" -> "Tor connected"
    "starting" -> "Connecting to Tor"
    else -> "Tor disconnected"
}

private fun Appearance.label(): String = when (this) {
    Appearance.System -> "System default"
    Appearance.Light -> "Light"
    Appearance.Dark -> "Dark"
}

@Composable
private fun SettingsProfile(viewModel: ChatViewModel) {
    val identity by viewModel.identity.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val name = identity?.displayName.orEmpty()

    Row(
        Modifier.fillMaxWidth().padding(vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Monogram(name.ifBlank { "Veil" })
        Column {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "Direct messages and groups",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    SettingsSectionLabel("Identity")
    SettingsInfoRow("Display name", name.ifBlank { "Not set" })
    SettingsInfoRow("User ID", identity?.userId ?: "Not set", monospace = true, copyable = identity != null)
    SettingsInfoRow(
        "Onion address",
        status.onionAddress ?: "Not connected",
        monospace = true,
        copyable = status.onionAddress != null
    )
    SettingsNote(
        "The display name is shared with contacts when you pair an invite, and it is fixed when the " +
            "identity is created. Safety numbers depend on the user ID and keys, not on this name."
    )
}

@Composable
private fun SettingsConnection(viewModel: ChatViewModel) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val bootRestart by viewModel.bootRestartFlow.collectAsStateWithLifecycle()
    val autoConnect by viewModel.torAutoConnectFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val power = remember { context.getSystemService(PowerManager::class.java) }
    val ignoringBattery = power.isIgnoringBatteryOptimizations(context.packageName)
    val torOn = status.tor == "on" || status.tor == "starting"

    SettingsSectionLabel("Tor network")
    SettingsSwitchRow(
        title = "Tor connection",
        summary = "Route Veil through the Tor network",
        checked = torOn,
        onCheckedChange = { wanted -> if (wanted) viewModel.startTor() else viewModel.stopTor() }
    )
    SettingsInfoRow("Status", connectionSummary(status.tor))
    status.onionAddress?.let { SettingsInfoRow("Published onion", it, monospace = true, copyable = true) }
    status.lastError?.let { SettingsNote(it, error = true) }

    SettingsSectionLabel("Startup")
    SettingsSwitchRow(
        title = "Connect at app startup",
        summary = "Open the Tor connection automatically when Veil is opened",
        checked = autoConnect,
        onCheckedChange = { wanted ->
            viewModel.setTorAutoConnect(wanted)
            if (wanted && status.tor == "off") viewModel.startTor()
        }
    )
    SettingsSwitchRow(
        title = "Restart on boot",
        summary = "Reconnect to Tor automatically after the device restarts",
        checked = bootRestart,
        onCheckedChange = viewModel::setBootRestart
    )

    SettingsSectionLabel("Background delivery")
    SettingsNote(
        if (ignoringBattery) {
            "Battery optimization is already disabled for Veil."
        } else {
            "Android may delay background network access. Allowing unrestricted battery use gives the " +
                "most reliable delivery."
        }
    )
    SettingsNavRow("Open battery settings") {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
        )
    }
}

@Composable
private fun SettingsNotifications(viewModel: ChatViewModel) {
    val context = LocalContext.current
    val preview by viewModel.notificationPreviewFlow.collectAsStateWithLifecycle()
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val granted = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    SettingsSectionLabel("Permission")
    SettingsNote(
        if (granted) {
            "Veil can post message alerts. Messages are announced immediately after authenticated receipt."
        } else {
            "Without notification permission Veil cannot alert you to incoming messages."
        }
    )
    SettingsNavRow("Enable notifications") {
        if (Build.VERSION.SDK_INT >= 33) {
            permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        }
    }

    SettingsSectionLabel("Lock screen")
    SettingsSwitchRow(
        title = "Show message previews",
        summary = "Off by default for lock-screen privacy",
        checked = preview,
        onCheckedChange = viewModel::setNotificationPreview
    )
}

@Composable
private fun SettingsAppearance(viewModel: ChatViewModel) {
    val appearance by viewModel.appearanceFlow.collectAsStateWithLifecycle()

    SettingsSectionLabel("Theme")
    Appearance.entries.forEach { option ->
        SettingsRadioRow(
            title = option.label(),
            selected = appearance == option,
            onClick = { viewModel.setAppearance(option) }
        )
    }
    SettingsNote("System default follows the device dark-mode setting.")
}

@Composable
private fun SettingsPrivacy(viewModel: ChatViewModel) {
    SettingsSectionLabel("Encryption")
    SettingsNote(
        "Messages are protected with the Signal protocol and Kyber prekeys. There is no cleartext " +
            "fallback and no server that can read them."
    )

    SettingsSectionLabel("On this device")
    SettingsNote("Screenshots and screen recording are blocked system-wide while Veil is open.")
    SettingsNote("Local data is encrypted with SQLCipher using a key wrapped by the Android Keystore.")

    SettingsSectionLabel("What Veil does not do")
    SettingsNote("No accounts, phone numbers, analytics, cloud backups, device transfer, or offline queue.")
    SettingsNote("If a contact is offline, sending fails instead of queueing the message.")

    SettingsSectionLabel("Verification")
    SettingsNote(
        "Compare each contact's 60-digit safety number over a second channel before trusting a " +
            "conversation. A mismatch means remove the contact and exchange a new invite."
    )
    SettingsNavRow("Contacts", "Verify or remove a contact") {
        viewModel.navigate(Screen.Contacts)
    }
}

@Composable
private fun SettingsAbout() {
    SettingsInfoRow("App", "Veil")
    SettingsInfoRow("Version", BuildConfig.VERSION_NAME)
    SettingsInfoRow("Build type", BuildConfig.BUILD_TYPE)
    SettingsNote(
        "Account-free messaging over Tor v3 onion services with Signal Protocol encryption. " +
            "Each device hosts its own onion service; there is no central provider."
    )
}
