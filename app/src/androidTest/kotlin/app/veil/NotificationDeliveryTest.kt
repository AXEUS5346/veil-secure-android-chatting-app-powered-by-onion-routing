package app.veil

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.veil.data.MessageRecord
import app.veil.data.SettingsStore
import app.veil.notifications.ActiveConversation
import app.veil.notifications.AndroidNotifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises the real notification stack on a device: channel and permission state, posting,
 * threaded content, suppression for the visible conversation, and cancellation.
 */
@RunWith(AndroidJUnit4::class)
class NotificationDeliveryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val settings = SettingsStore(context)
    private val conversations = mutableListOf<String>()

    @After
    fun cleanUp() {
        val notifier = notifier()
        conversations.forEach(notifier::cancelConversation)
    }

    @Test
    fun postsThreadedMessageNotificationThatCanBeDismissed() {
        assumeTrue(manager.areNotificationsEnabled())
        val conversation = conversation("thread")
        val notifier = notifier()
        val title = "Peer ${conversation.takeLast(6)}"

        notifier.notifyMessage(message("m1", conversation, "first"), title, title, null)
        notifier.notifyMessage(message("m2", conversation, "second"), title, title, null)

        // Notification updates are applied by the system asynchronously: wait for the second
        // message rather than reading whichever revision happens to be active.
        val posted = awaitPosted(title) { styleOf(it).messages.size == 2 }
        assertNotNull("notification was not posted", posted)
        val style = styleOf(posted!!)
        assertEquals("both messages should be threaded", 2, style.messages.size)
        // Previews are off by default, so the body never reaches the notification.
        assertEquals("New encrypted message", style.messages.last().text)
        assertNotNull("tap target missing", posted.notification.contentIntent)

        notifier.cancelConversation(conversation)
        assertTrue("notification should be gone", awaitGone(title))
    }

    @Test
    fun suppressesNotificationForVisibleConversation() {
        assumeTrue(manager.areNotificationsEnabled())
        val conversation = conversation("open")
        val title = "Peer ${conversation.takeLast(6)}"
        val notifier = notifier(ActiveConversation().apply { enter(conversation) })

        notifier.notifyMessage(message("m3", conversation, "hello"), title, title, null)

        assertTrue("open conversation must not notify", posted(title) == null)
    }

    @Test
    fun tapIntentCarriesTheConversationId() {
        val intent = notifier().conversationIntent("direct:abc")
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("direct:abc", intent.getStringExtra(MainActivity.EXTRA_CONVERSATION_ID))
        assertEquals(MainActivity::class.java.name, intent.component?.className)
    }

    private fun notifier(active: ActiveConversation = ActiveConversation()) =
        AndroidNotifications(context, settings, active) { "Tester" }

    private fun conversation(kind: String): String =
        "direct:$kind-${System.nanoTime()}".also { conversations += it }

    private fun message(id: String, conversation: String, body: String): MessageRecord {
        val now = System.currentTimeMillis()
        return MessageRecord(
            id = id,
            conversationId = conversation,
            senderId = "peer",
            counter = 1,
            timestamp = now,
            receivedAt = now,
            body = body,
            outgoing = false,
            status = MessageRecord.DELIVERED
        )
    }

    private fun posted(title: String): StatusBarNotification? =
        manager.activeNotifications.firstOrNull {
            it.notification.channelId == MESSAGE_CHANNEL &&
                it.notification.extras.getString(Notification.EXTRA_TITLE) == title
        }

    private fun styleOf(notification: StatusBarNotification): NotificationCompat.MessagingStyle =
        requireNotNull(
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification.notification)
        ) { "MessagingStyle missing" }

    private fun awaitPosted(
        title: String,
        condition: (StatusBarNotification) -> Boolean
    ): StatusBarNotification? {
        val deadline = SystemClock.elapsedRealtime() + 3_000
        while (SystemClock.elapsedRealtime() < deadline) {
            posted(title)?.let { if (condition(it)) return it }
            Thread.sleep(50)
        }
        return posted(title)
    }

    private fun awaitGone(title: String): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 3_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (posted(title) == null) return true
            Thread.sleep(50)
        }
        return posted(title) == null
    }

    private companion object {
        const val MESSAGE_CHANNEL = "veil_messages_v1"
    }
}
