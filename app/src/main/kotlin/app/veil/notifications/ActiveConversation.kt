package app.veil.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The conversation the user is currently looking at. Message notifications for it are suppressed
 * and dismissed: the transcript is already on screen.
 */
class ActiveConversation {
    private val state = MutableStateFlow<String?>(null)

    val current: StateFlow<String?> = state.asStateFlow()

    fun enter(conversationId: String) {
        state.value = conversationId
    }

    fun leave(conversationId: String) {
        if (state.value == conversationId) state.value = null
    }
}
