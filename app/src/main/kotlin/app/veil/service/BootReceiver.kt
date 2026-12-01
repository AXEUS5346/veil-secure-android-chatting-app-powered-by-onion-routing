package app.veil.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.veil.VeilApplication

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val application = context.applicationContext as? VeilApplication ?: return
        val enabled = application.container.settings.bootRestart
        if (enabled && application.container.identity.current.value != null) {
            runCatching { VeilService.start(context) }
        }
    }
}
