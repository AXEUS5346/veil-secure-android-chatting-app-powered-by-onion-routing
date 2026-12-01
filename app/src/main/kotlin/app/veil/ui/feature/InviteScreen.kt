package app.veil.ui.feature

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.protocol.InviteLink
import app.veil.ui.ChatViewModel
import app.veil.ui.widget.ScreenTopBar

@Composable
fun InviteScreen(viewModel: ChatViewModel) {
    val encoded by viewModel.invite.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val expiresAt by viewModel.inviteExpiresAt.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { if (encoded == null) viewModel.refreshInvite() }

    val link = remember(encoded) { encoded?.let(InviteLink::toLink) }
    var expanded by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("Share your invite", onBack = viewModel::goBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // The link is long, so the actions come first: on a phone the buttons would otherwise
            // sit below the fold and look missing.
            if (link == null) {
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        if (status.tor == "on") "Creating your invite…" else "Waiting for Tor to connect…",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "Your invite needs the onion service. This takes a few seconds.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "Could not create an invite.",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Button(onClick = viewModel::createInvite, modifier = Modifier.fillMaxWidth()) {
                        Text("Try again")
                    }
                }
            } else {
                Text(
                    buildString {
                        append("Ready · single use")
                        append(" · ")
                        append(
                            expiresAt?.let {
                                "expires " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date(it))
                            } ?: "expires in 24 hours"
                        )
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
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
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Copy invite link") }
            }

            Text(
                "Send this to one person through a channel you already trust. They connect on their " +
                    "own when they open the link — there is nothing to approve here. The link carries " +
                    "your Tor access and cryptographic keys, expires in 24 hours, and works once.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (link != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Link · ${link.filterNot { it == '\n' }.length} characters",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Hide" else "Show full link")
                    }
                    TextButton(onClick = viewModel::refreshInvite, enabled = !busy) {
                        Text("New link")
                    }
                }
                if (expanded) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            link,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                        )
                    }
                } else {
                    Text(
                        link,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Paste this link on the other device, or send it there directly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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
