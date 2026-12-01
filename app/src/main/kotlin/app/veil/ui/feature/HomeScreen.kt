package app.veil.ui.feature

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.data.ConversationRecord
import app.veil.engine.EngineStatus
import app.veil.ui.ChatViewModel
import app.veil.ui.Screen
import app.veil.ui.theme.Motion
import app.veil.ui.widget.Monogram
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun listTimestamp(epochMillis: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = epochMillis }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    val date = Date(epochMillis)
    // Built per call so a locale change while the app is running is honoured.
    val format = if (sameDay) "HH:mm" else "MMM d"
    return SimpleDateFormat(format, Locale.getDefault()).format(date)
}

@Composable
fun HomeScreen(viewModel: ChatViewModel) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.markNotificationPromptAsked()
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && !viewModel.notificationPromptAsked) {
            permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(Modifier.fillMaxSize()) {
        HomeTopBar(
            onContacts = { viewModel.navigate(Screen.Contacts) },
            onSettings = { viewModel.navigate(Screen.Settings()) }
        )
        ConnectionBanner(
            visible = status.tor != "on" || status.lastError != null,
            status = status,
            onConnect = viewModel::startTor
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(
                targetState = conversations.isEmpty(),
                modifier = Modifier.fillMaxSize(),
                label = "list-or-empty",
                transitionSpec = {
                    fadeIn(tween(Motion.Medium2, easing = Motion.StandardDecelerate)) togetherWith
                        fadeOut(tween(Motion.Short3, easing = Motion.StandardAccelerate))
                }
            ) { empty ->
                if (empty) {
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("No conversations yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Add a verified contact or create a private group.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(conversations, key = { it.id }) { conversation ->
                            ConversationRow(conversation) { viewModel.navigate(Screen.Chat(conversation.id)) }
                        }
                    }
                }
            }
            ExtendedFloatingActionButton(
                onClick = { viewModel.navigate(Screen.Contacts) },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("New chat") },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .scaleIn()
            )
        }
    }
}

/** One-shot entrance for the primary action: fade and grow from 0.8, as Messages' FAB shows. */
@Composable
private fun Modifier.scaleIn(): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(Motion.Medium3, easing = Motion.EmphasizedDecelerate)) }
    return graphicsLayer {
        alpha = progress.value
        val scale = 0.8f + 0.2f * progress.value
        scaleX = scale
        scaleY = scale
    }
}

@Composable
private fun HomeTopBar(onContacts: () -> Unit, onSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Veil",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).padding(start = 12.dp)
        )
        IconButton(onClick = onContacts) {
            Icon(Icons.Filled.People, contentDescription = "Contacts")
        }
        IconButton(onClick = onSettings) {
            Icon(Icons.Filled.Settings, contentDescription = "Settings")
        }
    }
}

/** Replaces the permanent connection card: only visible while Tor is unusable. */
@Composable
private fun ConnectionBanner(visible: Boolean, status: EngineStatus, onConnect: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.fillMaxWidth(),
        enter = expandVertically(
            animationSpec = tween(Motion.Medium2, easing = Motion.StandardDecelerate)
        ) + fadeIn(animationSpec = tween(Motion.Medium2, easing = Motion.StandardDecelerate)),
        exit = shrinkVertically(
            animationSpec = tween(Motion.Short4, easing = Motion.StandardAccelerate)
        ) + fadeOut(animationSpec = tween(Motion.Short3, easing = Motion.StandardAccelerate))
    ) {
        Card(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        when {
                            status.tor == "starting" && status.torProgress > 0 ->
                                "Connecting to Tor… ${status.torProgress}%"
                            status.tor == "starting" -> "Connecting to Tor…"
                            else -> "Not connected to Tor"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Veil sends only while Tor is connected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    status.lastError?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
                if (status.tor != "starting") {
                    Button(onClick = onConnect) { Text("Connect") }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(conversation: ConversationRecord, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Monogram(conversation.title)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(
                conversation.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                if (conversation.type == ConversationRecord.GROUP) "Private group" else "Direct message",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            listTimestamp(conversation.updatedAt),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}
 