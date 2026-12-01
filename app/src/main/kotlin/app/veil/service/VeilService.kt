package app.veil.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.veil.MainActivity
import app.veil.R
import app.veil.VeilApplication
import app.veil.log.VeilLog
import app.veil.net.TorController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class VeilService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private val starting = java.util.concurrent.atomic.AtomicBoolean(false)
    private var torObserver: Job? = null
    private val container by lazy { (application as VeilApplication).container }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundNotification()
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "veil:tor-messaging").apply {
            setReferenceCounted(false)
            acquire()
        }
        VeilLog.i(VeilLog.SERVICE, "service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            VeilLog.i(VeilLog.SERVICE, "disconnect requested from the notification")
            stop()
            return START_NOT_STICKY
        }
        if (!container.engine.state.value.running && starting.compareAndSet(false, true)) {
            VeilLog.i(VeilLog.SERVICE, "starting Tor and the messaging engine")
            scope.launch {
                try {
                    val controller = container.createTorController()
                    // Progress reaches the notification and the home banner before the engine runs.
                    torObserver = launch {
                        controller.states.collect { tor ->
                            // The empty default state is the pre-start and teardown value; showing it
                            // would flash "offline" before Tor has had a chance to connect.
                            if (tor.status == "off" && tor.progress == 0 && tor.summary == null) return@collect
                            container.engine.setTorProgress(tor.progress, tor.summary)
                            syncTorState(tor)
                            val (title, text) = statusText(tor)
                            updateNotification(title, text)
                        }
                    }
                    val tor = controller.start()
                    container.engine.start()
                    container.engine.setTorState("on", tor.onionAddress)
                    VeilLog.i(VeilLog.SERVICE, "Tor and the messaging engine are running")
                } catch (error: Exception) {
                    VeilLog.e(VeilLog.SERVICE, "Tor failed to start", error)
                    container.engine.stop()
                    container.torController?.stop()
                    container.engine.reportError(error.message ?: "Tor failed to start")
                    updateNotification("Veil is offline", "Tor could not connect. Tap to retry.")
                    stop()
                } finally {
                    starting.set(false)
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        VeilLog.i(VeilLog.SERVICE, "task removed; keeping the connection service alive")
    }

    override fun onDestroy() {
        VeilLog.i(VeilLog.SERVICE, "service destroyed")
        torObserver?.cancel()
        container.engine.stop()
        container.torController?.stop()
        container.torController = null
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun stop() {
        VeilLog.i(VeilLog.SERVICE, "stopping Tor and the messaging engine")
        torObserver?.cancel()
        container.engine.stop()
        container.torController?.stop()
        container.torController = null
        wakeLock?.let { if (it.isHeld) it.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Keeps the engine's view of Tor aligned with the daemon. The two used to be written only at
     * start-up, so a restart or a reload could leave the engine on "off" or "starting" while Tor was
     * serving the onion service; invite and pairing actions then failed asking for a connection that
     * already existed.
     */
    private fun syncTorState(tor: TorController.TorState) {
        val current = container.engine.state.value.tor
        when {
            tor.status == "on" && current != "on" -> {
                VeilLog.w(VeilLog.SERVICE, "engine had tor=$current while Tor is connected; resyncing")
                container.engine.setTorState("on", tor.onionAddress)
            }
            tor.status == "off" && current == "on" -> {
                VeilLog.w(VeilLog.SERVICE, "engine had tor=on while Tor stopped; resyncing")
                container.engine.setTorState("off", null)
            }
        }
    }

    private fun statusText(tor: TorController.TorState): Pair<String, String> = when {
        tor.status == "on" -> "Veil is connected" to "Tor connection active"
        tor.status == "off" -> "Veil is offline" to "Tor is not running. Tap to reconnect."
        tor.progress > 0 -> "Veil is connecting" to
            "Tor ${tor.progress}%" + (tor.summary?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "")
        !tor.summary.isNullOrBlank() -> "Veil is connecting" to tor.summary
        else -> "Veil is connecting" to "Starting Tor"
    }

    private fun startForegroundNotification() {
        val type = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID,
            buildNotification("Veil is connecting", "Starting Tor"),
            type
        )
    }

    private fun updateNotification(title: String, text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun buildNotification(title: String, text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, VeilService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, SERVICE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_veil)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .addAction(0, "Disconnect", stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(SERVICE_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    SERVICE_CHANNEL,
                    "Messaging service",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows when Veil maintains a Tor connection"
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
            )
            VeilLog.i(VeilLog.SERVICE, "created notification channel $SERVICE_CHANNEL")
        }
    }

    companion object {
        const val ACTION_START = "app.veil.action.START"
        const val ACTION_STOP = "app.veil.action.STOP"
        private const val SERVICE_CHANNEL = "veil_service_v1"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, VeilService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, VeilService::class.java).setAction(ACTION_STOP))
        }
    }
}
