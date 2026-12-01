package app.veil

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.veil.protocol.InviteLink
import app.veil.ui.ChatViewModel
import app.veil.ui.VeilApp

class MainActivity : ComponentActivity() {
    private val viewModel: ChatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            VeilApp(viewModel)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /**
     * Accepts an invite arriving as a `veil://invite` link or as shared plain text. The invite is
     * only handed to the ViewModel; importing still requires an explicit tap on the confirmation
     * screen, so an externally triggered intent cannot pair the device on its own.
     */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(EXTRA_CONVERSATION_ID)?.let(viewModel::openConversation)

        val candidate = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.trim()?.takeIf { it.isNotEmpty() } ?: return

        val encoded = if (candidate.startsWith(InviteLink.SCHEME + ":")) {
            InviteLink.fromLink(candidate)
        } else {
            // A pasted or forwarded invite may arrive as the raw token rather than a full link.
            InviteLink.fromLink(candidate) ?: candidate.takeIf { it.length <= 32 * 1024 }
        }
        encoded?.let(viewModel::receiveInvite)
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "veil.conversation_id"
    }
}
