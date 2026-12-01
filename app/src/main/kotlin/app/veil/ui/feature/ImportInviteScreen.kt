package app.veil.ui.feature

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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.ui.ChatViewModel
import app.veil.ui.widget.Monogram
import app.veil.ui.widget.ScreenTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Confirmation step for an invite that arrived from outside the app, as a `veil://` link or shared
 * text. Nothing is imported until the user taps Import, so an external intent cannot pair the
 * device on its own.
 */
@Composable
fun ImportInviteScreen(viewModel: ChatViewModel) {
    val encoded by viewModel.incomingInvite.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val preview = encoded?.let(viewModel::invitePreview)
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val torReady = status.tor == "on"

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("Incoming invite", onBack = {
            viewModel.consumeIncomingInvite()
            viewModel.goBack()
        })
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (encoded == null) {
                Text("This invite is no longer available.", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = viewModel::goBack) { Text("Back") }
                return@Column
            }

            if (preview == null) {
                Text("Invite sender", style = MaterialTheme.typography.labelLarge)
                Text(
                    "This link is not a readable Veil invite. It may be truncated or from another " +
                        "app. Do not import it unless you trust where it came from.",
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Monogram(preview.displayName)
                    Column {
                        Text(
                            preview.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "wants to connect with you",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    "Expires ${expiryLabel(preview.expiresAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    preview.onionAddress,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
                if (preview.expired) {
                    Text(
                        "This invite has already expired. Ask for a new one.",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Text(
                "Connecting grants this device Tor access to the sender and stores their keys. It " +
                    "happens on its own: nothing is waiting for the other side to approve. Compare " +
                    "the 60-digit safety number afterwards before sending anything sensitive.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!torReady) {
                // Connect starts Tor when it is down, so this is progress, not a blocker.
                Text(
                    "Tor is not connected yet. Connecting starts it and waits for the onion service.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

        }

        // Pinned below the scroll area: the explanation above can be long, and the one action that
        // matters must never end up off the screen.
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { encoded?.let(viewModel::importInvite) },
                enabled = !busy && preview != null && !preview.expired,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Connect") }
            TextButton(onClick = {
                viewModel.consumeIncomingInvite()
                viewModel.goBack()
            }, modifier = Modifier.fillMaxWidth()) { Text("Discard") }
        }
    }
}

private fun expiryLabel(expiresAt: Long): String {
    val remaining = expiresAt - System.currentTimeMillis()
    if (remaining <= 0) return "already"
    val minutes = remaining / 60_000
    if (minutes < 60) return "in $minutes min"
    val hours = minutes / 60
    return if (hours < 48) {
        "in $hours h"
    } else {
        SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(expiresAt))
    }
}
