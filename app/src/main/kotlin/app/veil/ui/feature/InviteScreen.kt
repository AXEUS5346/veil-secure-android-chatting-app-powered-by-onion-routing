package app.veil.ui.feature

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.protocol.InviteLink
import app.veil.ui.ChatViewModel
import app.veil.ui.widget.ScreenTopBar

@Composable
fun InviteScreen(viewModel: ChatViewModel) {
    val encoded by viewModel.invite.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) { if (encoded == null) viewModel.createInvite() }

    val link = remember(encoded) { encoded?.let(InviteLink::toLink) }

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("Share your invite", onBack = viewModel::goBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "Send this to one person through a channel you already trust. The link carries your " +
                    "Tor access and cryptographic keys, expires in 24 hours, and works only once.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = {
                    link?.let { value ->
                        val share = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_SUBJECT, "Veil invite")
                            putExtra(android.content.Intent.EXTRA_TEXT, value)
                        }
                        context.startActivity(
                            android.content.Intent.createChooser(share, "Share Veil invite")
                        )
                    }
                },
                enabled = link != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Share invite link") }

            OutlinedButton(
                onClick = {
                    link?.let { value ->
                        val clip = ClipData.newPlainText("Veil invite", value)
                        if (Build.VERSION.SDK_INT >= 33) {
                            clip.description.extras = android.os.PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                        context.getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(clip)
                        viewModel.reportCopied()
                    }
                },
                enabled = link != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Copy invite link") }

            if (link == null) {
                Text(
                    if (busy) "Creating your invite…" else "Could not create an invite.",
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Text(
                    "Paste this link on the other device, or open it there directly.",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    link,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Text(
                "Copying to the clipboard can expose the invite to other apps. After your contact " +
                    "imports it, compare the 60-digit safety number over a second channel and verify it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
