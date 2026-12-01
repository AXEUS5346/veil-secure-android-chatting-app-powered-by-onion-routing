package app.veil.ui.feature

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.data.ContactRecord
import app.veil.data.ConversationRecord
import app.veil.ui.ChatViewModel
import app.veil.ui.Screen
import app.veil.ui.widget.Monogram
import app.veil.ui.widget.ScreenTopBar

@Composable
fun ContactsScreen(viewModel: ChatViewModel) {
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    var revokeTarget by remember { mutableStateOf<ContactRecord?>(null) }

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("Contacts", onBack = viewModel::goBack)

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { viewModel.createInvite() },
                enabled = status.tor == "on",
                modifier = Modifier.weight(1f)
            ) { Text("Invite") }
            OutlinedButton(
                onClick = { viewModel.navigate(Screen.AddContact) },
                modifier = Modifier.weight(1f)
            ) { Text("Add") }
            OutlinedButton(
                onClick = { viewModel.navigate(Screen.NewGroup) },
                modifier = Modifier.weight(1f)
            ) { Text("Group") }
        }

        if (status.tor != "on") {
            Text(
                "Connect to Tor in Settings before creating an invite.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        if (contacts.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No contacts yet", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Share your invite or scan someone else’s.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(contacts, key = { it.userId }) { contact ->
                    ContactRow(
                        contact = contact,
                        online = status.peers[contact.userId]?.connected == true,
                        onClick = {
                            if (contact.verified) {
                                viewModel.navigate(Screen.Chat(ConversationRecord.directId(contact.userId)))
                            } else {
                                viewModel.navigate(Screen.VerifyContact(contact.userId))
                            }
                        },
                        onVerify = { viewModel.navigate(Screen.VerifyContact(contact.userId)) },
                        onRemove = { revokeTarget = contact }
                    )
                }
            }
        }
    }

    revokeTarget?.let { contact ->
        AlertDialog(
            onDismissRequest = { revokeTarget = null },
            title = { Text("Remove ${contact.displayName}?") },
            text = {
                Text(
                    "This deletes the direct conversation, cryptographic session, and local Tor " +
                        "authorization files. The other device is blocked by the app but retains its own copy."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteContact(contact.userId)
                    revokeTarget = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { revokeTarget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ContactRow(
    contact: ContactRecord,
    online: Boolean,
    onClick: () -> Unit,
    onVerify: () -> Unit,
    onRemove: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Monogram(contact.displayName)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(
                contact.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                when {
                    !contact.verified -> "Verification required"
                    online -> "Online"
                    else -> "Offline"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (!contact.verified) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!contact.verified) {
            TextButton(onClick = onVerify) { Text("Verify") }
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More options for ${contact.displayName}")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (!contact.verified) {
                    DropdownMenuItem(
                        text = { Text("Verify safety number") },
                        onClick = { menuOpen = false; onVerify() }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Remove") },
                    onClick = { menuOpen = false; onRemove() }
                )
            }
        }
    }
}
