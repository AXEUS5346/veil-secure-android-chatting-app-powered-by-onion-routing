package app.veil.ui.feature

import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.view.TextureView
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable as ComposeAnimatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.data.AttachmentRecord
import app.veil.data.MessageRecord
import app.veil.ui.ChatViewModel
import app.veil.ui.Screen
import app.veil.ui.theme.Motion
import app.veil.ui.widget.Monogram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(conversationId: String, viewModel: ChatViewModel) {
    val messageFlow = remember(conversationId) { viewModel.messages(conversationId) }
    val messages by messageFlow.collectAsStateWithLifecycle()
    val reactions by viewModel.reactions.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val localIdentity by viewModel.identity.collectAsStateWithLifecycle()
    val contactId = conversationId.removePrefix("direct:")
    val isDirect = conversationId.startsWith("direct:")
    val contact = viewModel.contact(contactId)
    val group = viewModel.group(conversationId)
    val title = contact?.displayName ?: group?.name ?: "Conversation"
    val online = if (isDirect) {
        status.peers[contactId]?.connected == true
    } else {
        group?.let { current ->
            if (current.ownerId == localIdentity?.userId) {
                current.members.filter { it.userId != current.ownerId }
                    .all { status.peers[it.userId]?.connected == true }
            } else {
                status.peers[current.ownerId]?.connected == true
            }
        } == true
    }
    val verified = !isDirect || contact?.verified == true
    var draft by remember { mutableStateOf("") }
    var emojiPicker by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { viewModel.sendMedia(conversationId, it, draft) }
    }

    // The transcript on screen is the one whose notifications are pointless.
    DisposableEffect(conversationId) {
        viewModel.setActiveConversation(conversationId)
        onDispose { viewModel.clearActiveConversation(conversationId) }
    }

    // Only follow the newest message when the reader is already at the end, so scrolling back
    // through history is not hijacked by inbound traffic.
    LaunchedEffect(messages.size) {
        if (messages.isEmpty()) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()
        val nearBottom = lastVisible == null || lastVisible.index >= messages.lastIndex - 1
        if (nearBottom) listState.animateScrollToItem(messages.lastIndex)
    }

    // Snapshot the transcript on entry so existing history stays still while the first live
    // arrival in an empty chat still receives the bubble entrance.
    var settled by remember(conversationId) {
        mutableStateOf<Set<String>>(messageFlow.value.mapTo(mutableSetOf()) { it.id })
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = viewModel::goBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Monogram(title, size = 40.dp, modifier = Modifier.padding(start = 4.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        !verified -> "Verification required"
                        group?.state == app.veil.data.GroupRecord.PENDING -> "Secure group setup in progress"
                        online -> "Online"
                        else -> "Offline — messages are not queued"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (!verified) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isDirect || (group != null && group.ownerId != localIdentity?.userId)) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (isDirect) {
                            DropdownMenuItem(
                                text = { Text(if (contact?.verified == true) "Safety number" else "Verify contact") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.navigate(Screen.VerifyContact(contactId))
                                }
                            )
                        }
                        group?.let { current ->
                            if (current.ownerId != localIdentity?.userId) {
                                DropdownMenuItem(
                                    text = { Text("Leave group") },
                                    onClick = {
                                        menuOpen = false
                                        viewModel.leaveGroup(current.id)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages, key = { it.id }, contentType = { if (it.body.isNotBlank()) "text" else "media" }) { message ->
                // Read `settled` here, at the leaf, so a new arrival invalidates only the affected
                // row rather than the whole transcript.
                val animateIn = message.id !in settled
                val attachment = viewModel.attachment(message.id)
                MessageBubble(
                    message = message,
                    attachment = attachment,
                    reactions = reactions.filter { it.messageId == message.id },
                    animateIn = animateIn,
                    viewModel = viewModel,
                    onReact = { emoji -> viewModel.react(conversationId, message.id, emoji) },
                    onEntered = { settled = settled + message.id }
                )
            }
        }

        AnimatedVisibility(
            visible = emojiPicker,
            enter = expandVertically(
                animationSpec = tween(Motion.Short4, easing = Motion.Standard),
                expandFrom = Alignment.Top
            ) + fadeIn(
                animationSpec = tween(Motion.Short2, delayMillis = Motion.Short2)
            ),
            exit = shrinkVertically(
                animationSpec = tween(Motion.Short4, easing = Motion.Standard),
                shrinkTowards = Alignment.Top
            ) + fadeOut(animationSpec = tween(Motion.Short2))
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("😀", "😂", "❤️", "👍", "🎉", "😢", "😮", "🙏").forEach { emoji ->
                    TextButton(onClick = { draft += emoji; emojiPicker = false }) { Text(emoji) }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { emojiPicker = !emojiPicker }) {
                Icon(Icons.Filled.EmojiEmotions, contentDescription = "Insert emoji")
            }
            IconButton(
                onClick = { picker.launch("*/*") },
                enabled = verified && online
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Attach media")
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(16_384) },
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (online) "Message" else "Contact offline") },
                enabled = verified && online
            )
            Button(
                onClick = {
                    viewModel.sendText(conversationId, draft)
                    draft = ""
                },
                enabled = verified && online && draft.isNotBlank(),
                modifier = Modifier.padding(start = 8.dp)
            ) { Text("Send") }
        }
    }
}

@Composable
private fun MessageBubble(
    message: MessageRecord,
    attachment: AttachmentRecord?,
    reactions: List<app.veil.data.ReactionRecord>,
    animateIn: Boolean,
    viewModel: ChatViewModel,
    onReact: (String) -> Unit,
    onEntered: () -> Unit
) {
    val outgoing = message.outgoing
    var showReactions by remember(message.id) { mutableStateOf(false) }
    val date = remember(message.timestamp) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
    }
    // Messages-style tailless bubble: the small corner marks the sender.
    val bubbleShape = if (outgoing) {
        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 4.dp, bottomEnd = 20.dp)
    }

    // Entrance mirrors Messages' m3_motion_fade_enter: alpha 0->1 with scale 0.8->1 over medium4 on
    // the emphasized-decelerate curve. Progress is held in a leaf Animatable so the per-frame value
    // never reaches composition or UiState.
    val enter = remember(message.id) { ComposeAnimatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(message.id, animateIn) {
        if (!animateIn) return@LaunchedEffect
        try {
            enter.animateTo(1f, tween(Motion.Medium4, easing = Motion.EmphasizedDecelerate))
        } finally {
            onEntered()
        }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start) {
        Surface(
            color = if (outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = bubbleShape,
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .graphicsLayer {
                    val progress = enter.value
                    alpha = progress
                    val scale = 0.8f + 0.2f * progress
                    scaleX = scale
                    scaleY = scale
                    // Grow out of the sender's corner, matching the tailless bubble shape.
                    transformOrigin = TransformOrigin(if (outgoing) 1f else 0f, 1f)
                }
                .clickable { showReactions = !showReactions }
        ) {
            Column(Modifier.padding(10.dp)) {
                if (message.body.isNotBlank()) Text(message.body)
                attachment?.let { MediaContent(it, viewModel) }
                Text(
                    "$date · ${if (message.status == MessageRecord.DELIVERED) "Delivered" else message.status}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Messages' own reaction sheet motion: slide from 100% below over medium4 on decelerate,
        // and out over medium3 on accelerate. Expanded here so it reveals in place under the bubble.
        AnimatedVisibility(
            visible = showReactions,
            enter = expandVertically(
                animationSpec = tween(Motion.Medium4, easing = Motion.AndroidDecelerate),
                expandFrom = Alignment.Bottom
            ) + slideInVertically(
                animationSpec = tween(Motion.Medium4, easing = Motion.AndroidDecelerate)
            ) { full -> full },
            exit = shrinkVertically(
                animationSpec = tween(Motion.Medium3, easing = Motion.AndroidAccelerate),
                shrinkTowards = Alignment.Bottom
            ) + slideOutVertically(
                animationSpec = tween(Motion.Medium3, easing = Motion.AndroidAccelerate)
            ) { full -> full }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                listOf("❤️", "😂", "👍", "😮", "😢", "🙏").forEach { emoji ->
                    TextButton(onClick = { onReact(emoji); showReactions = false }) { Text(emoji) }
                }
            }
        }

        AnimatedVisibility(
            visible = reactions.isNotEmpty(),
            enter = fadeIn(animationSpec = tween(Motion.Medium2, easing = Motion.StandardDecelerate)),
            exit = fadeOut(animationSpec = tween(Motion.Short3, easing = Motion.StandardAccelerate))
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                reactions.groupBy { it.emoji }.forEach { (emoji, values) ->
                    Text("$emoji ${values.size}", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun MediaContent(attachment: AttachmentRecord, viewModel: ChatViewModel) {
    if (attachment.mimeType.startsWith("image/")) {
        val drawable by produceState<Drawable?>(null, attachment.id, attachment.status) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    viewModel.decryptImage(attachment.id)?.let { bytes ->
                        android.graphics.ImageDecoder.decodeDrawable(
                            android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
                        )
                    }
                }.getOrNull()
            }
        }
        if (attachment.status == AttachmentRecord.RECEIVING) {
            Text("Receiving image…")
        }
        AndroidView(
            factory = { context -> ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true } },
            update = { view ->
                view.setImageDrawable(drawable)
                (drawable as? Animatable)?.start()
            },
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
        )
    } else {
        EncryptedVideoPlayer(attachment, viewModel)
    }
}

@Composable
private fun EncryptedVideoPlayer(attachment: AttachmentRecord, viewModel: ChatViewModel) {
    val opened by produceState<app.veil.data.MediaRepository.OpenedMedia?>(
        null, attachment.id, attachment.status
    ) {
        value = withContext(Dispatchers.IO) { viewModel.openMedia(attachment.id) }
    }
    val current = opened
    if (current == null) {
        Text(if (attachment.status == AttachmentRecord.RECEIVING) "Receiving video…" else "Video unavailable")
        return
    }
    AndroidView(
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var player: MediaPlayer? = null
                    override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                        player = MediaPlayer().apply {
                            setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                    .build()
                            )
                            setDataSource(app.veil.ui.media.EncryptedVideoSource(current.record, current.file.absolutePath))
                            setSurface(android.view.Surface(surface))
                            setOnVideoSizeChangedListener { _, videoWidth, videoHeight ->
                                layoutParams = layoutParams.apply {
                                    this.width = width.coerceAtMost(1280)
                                    this.height = (this.width * videoHeight / videoWidth.coerceAtLeast(1))
                                }
                            }
                            setOnPreparedListener { start() }
                            prepareAsync()
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
                        player?.release(); player = null; return true
                    }
                    override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) = Unit
                }
            }
        },
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
    )
}