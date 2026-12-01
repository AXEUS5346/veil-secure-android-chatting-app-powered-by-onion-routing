package app.veil.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import app.veil.MainActivity
import app.veil.R
import app.veil.data.AttachmentRecord
import app.veil.data.MessageRecord
import app.veil.data.SettingsStore
import app.veil.log.VeilLog
import java.security.MessageDigest

class AndroidNotifications(
    private val context: Context,
    private val settings: SettingsStore,
    private val activeConversation: ActiveConversation,
    private val localName: () -> String?
) : NotificationPresenter {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /**
     * Threading history per conversation, so an ongoing conversation shows its last messages in the
     * notification instead of only the newest one. Guarded because deliveries arrive on IO threads.
     */
    private val history = mutableMapOf<String, MutableList<NotificationCompat.MessagingStyle.Message>>()

    init {
        if (manager.getNotificationChannel(MESSAGE_CHANNEL) == null) {
            val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            manager.createNotificationChannel(
                NotificationChannel(MESSAGE_CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Immediate notifications for received messages"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 150, 80, 150)
                    setSound(sound, AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                    enableLights(true)
                    lightColor = 0xFF2F6B57.toInt()
                    setShowBadge(true)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
            VeilLog.i(VeilLog.NOTIFICATIONS, "created notification channel $MESSAGE_CHANNEL")
        }
    }

    override fun notifyMessage(message: MessageRecord, title: String, senderName: String, attachment: AttachmentRecord?) {
        if (!manager.areNotificationsEnabled()) {
            VeilLog.w(VeilLog.NOTIFICATIONS, "notifications are blocked; dropped message notification")
            return
        }
        val conversationId = message.conversationId
        if (activeConversation.current.value == conversationId) {
            VeilLog.d(VeilLog.NOTIFICATIONS) { "suppressed notification for the open conversation" }
            return
        }
        val showPreview = settings.notificationPreview
        val text = when {
            attachment != null -> when {
                attachment.mimeType.startsWith("video/") -> "Sent a video"
                attachment.mimeType == "image/gif" -> "Sent a GIF"
                attachment.mimeType.startsWith("image/") -> "Sent an image"
                else -> "Sent an attachment"
            }
            showPreview -> message.body
            else -> "New encrypted message"
        }
        val messages = synchronized(history) {
            val entries = history.getOrPut(conversationId) { mutableListOf() }
            entries += NotificationCompat.MessagingStyle.Message(
                text,
                message.timestamp,
                Person.Builder().setName(senderName).build()
            )
            while (entries.size > MAX_THREAD_MESSAGES) entries.removeAt(0)
            entries.toList()
        }
        val style = NotificationCompat.MessagingStyle(
            Person.Builder().setName(localName() ?: "You").build()
        )
        messages.forEach { style.addMessage(it) }
        val publicText = if (showPreview) text else "New encrypted message"
        val notification = NotificationCompat.Builder(context, MESSAGE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_veil)
            .setColor(0xFF2F6B57.toInt())
            .setContentTitle(title)
            .setContentText(publicText)
            .setStyle(style)
            .setContentIntent(conversationIntent(conversationId).let { intent ->
                PendingIntent.getActivity(
                    context, notificationId(conversationId), intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            })
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, MESSAGE_CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_veil)
                    .setColor(0xFF2F6B57.toInt())
                    .setContentTitle("Veil")
                    .setContentText("New encrypted message")
                    .setContentIntent(PendingIntent.getActivity(
                        context, notificationId(conversationId),
                        Intent(context, MainActivity::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    ))
                    .setAutoCancel(true)
                    .build()
            )
            .setNumber(messages.size)
            .setLights(0xFF2F6B57.toInt(), 500, 500)
            .build()
        manager.notify(notificationId(conversationId), notification)
        VeilLog.d(VeilLog.NOTIFICATIONS) {
            "posted notification with ${messages.size} message(s), preview=$showPreview"
        }
    }

    override fun cancelConversation(conversationId: String) {
        synchronized(history) { history.remove(conversationId) }
        manager.cancel(notificationId(conversationId))
        VeilLog.d(VeilLog.NOTIFICATIONS) { "cancelled notification" }
    }

    /** Intent that opens [conversationId]; carries no message content. */
    internal fun conversationIntent(conversationId: String): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(MainActivity.EXTRA_CONVERSATION_ID, conversationId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    internal fun notificationId(conversationId: String): Int =
        MessageDigest.getInstance("SHA-256").digest(conversationId.toByteArray()).copyOf(4)
            .fold(1) { value, byte -> value * 31 + (byte.toInt() and 0xff) } and 0x7fffffff

    companion object {
        private const val MESSAGE_CHANNEL = "veil_messages_v1"
        private const val MAX_THREAD_MESSAGES = 6
    }
}
