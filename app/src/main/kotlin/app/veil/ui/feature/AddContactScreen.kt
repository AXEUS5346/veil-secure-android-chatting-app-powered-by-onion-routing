package app.veil.ui.feature

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.ui.ChatViewModel
import app.veil.ui.widget.ScreenTopBar
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun AddContactScreen(viewModel: ChatViewModel) {
    var pasted by remember { mutableStateOf("") }
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val pairingPending by viewModel.pairingPending.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.takeIf { it.isNotBlank() }?.let(viewModel::importInvite)
    }
    // An invite is a few thousand characters, so it is read as a whole and only described here.
    val preview = remember(pasted) {
        if (pasted.isBlank()) null else runCatching { viewModel.invitePreview(pasted) }.getOrNull()
    }

    fun pasteFromClipboard() {
        val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString()
            ?.trim()
        if (!text.isNullOrEmpty()) pasted = text.take(32 * 1024)
    }

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("Add a contact", onBack = viewModel::goBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "Ask your contact for a Veil invite, then paste it here. Never accept one from a " +
                    "source you do not trust: the link is what grants access."
            )
            Button(onClick = ::pasteFromClipboard, modifier = Modifier.fillMaxWidth()) {
                Text("Paste invite from clipboard")
            }
            OutlinedButton(
                onClick = {
                    scanner.launch(
                        ScanOptions()
                            .setDesiredBarcodeFormats(com.google.zxing.BarcodeFormat.QR_CODE.name)
                            .setPrompt("Scan a Veil invite")
                            .setBeepEnabled(false)
                            .setOrientationLocked(false)
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Scan invite QR") }

            // Capped to three lines: the field scrolls internally instead of pushing the actions
            // off the screen, which is what a multi-thousand-character paste used to do.
            OutlinedTextField(
                value = pasted,
                onValueChange = { pasted = it.take(32 * 1024) },
                label = { Text("Signed invite or veil:// link") },
                minLines = 3,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            if (pairingPending) {
                Text(
                    "A pairing attempt is still open. If it never finished, cancel it and use a " +
                        "fresh link — an invite works only once.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = viewModel::cancelPairing, enabled = !busy) {
                    Text("Cancel pending pairing")
                }
            }

            if (preview != null) {
                Text(
                    "Invite from ${preview.displayName}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    preview.onionAddress,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (preview.expired) {
                    Text(
                        "This invite has expired. Ask for a new one.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            } else if (pasted.isNotBlank()) {
                Text(
                    "That does not look like a complete Veil invite. Copy the whole link, including " +
                        "everything after veil://invite?.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        // Actions stay pinned so they are reachable whatever the pasted text does to the layout.
        Row(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = { viewModel.importInvite(pasted) },
                enabled = pasted.isNotBlank() && !busy,
                modifier = Modifier.weight(1f)
            ) { Text("Connect") }
            TextButton(onClick = { pasted = "" }, enabled = pasted.isNotEmpty()) { Text("Clear") }
        }
    }
}
