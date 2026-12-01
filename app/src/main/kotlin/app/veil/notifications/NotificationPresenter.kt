package app.veil.notifications

import app.veil.data.AttachmentRecord
import app.veil.data.MessageRecord

interface NotificationPresenter {
    fun notifyMessage(message: MessageRecord, title: String, senderName: String, attachment: AttachmentRecord?)
    fun cancelConversation(conversationId: String)
}
