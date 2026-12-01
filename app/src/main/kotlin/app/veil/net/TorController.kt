package app.veil.net

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.veil.BuildConfig
import app.veil.log.VeilLog
import app.veil.protocol.Limits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.freehaven.tor.control.RawEventListener
import net.freehaven.tor.control.TorControlCommands
import net.freehaven.tor.control.TorControlConnection
import org.torproject.jni.TorService
import java.io.File

class TorController(
    private val context: Context,
    private val localPort: Int,
    private val clientAuthDirectory: File
) {
    private val state = MutableStateFlow(TorState())
    val states: StateFlow<TorState> = state.asStateFlow()
    private var service: TorService? = null
    private var bound = false
    private val authLock = Any()

    @Volatile private var failure: String? = null

    /** Set while we are tearing Tor down so the stopping broadcasts are not reported as errors. */
    @Volatile private var stopping = false

    /** True once Tor has a usable circuit; only a fallback readiness signal, see [awaitBootstrap]. */
    @Volatile private var circuitEstablished = false

    /** Tor's own notice/warn/error events, relayed to logcat. */
    private val torLogListener = RawEventListener { keyword, data ->
        if (data.isNullOrBlank()) return@RawEventListener
        when (keyword) {
            TorControlCommands.EVENT_ERR_MSG -> VeilLog.e(VeilLog.TOR, "tor: $data")
            TorControlCommands.EVENT_WARN_MSG -> VeilLog.w(VeilLog.TOR, "tor: $data")
            else -> VeilLog.d(VeilLog.TOR) { "tor: $data" }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getStringExtra(TorService.EXTRA_SERVICE_PACKAGE_NAME) != context.packageName) return
            when (intent.action) {
                TorService.ACTION_STATUS -> onStatus(intent.getStringExtra(TorService.EXTRA_STATUS))
                TorService.ACTION_ERROR -> {
                    val detail = intent.getStringExtra(Intent.EXTRA_TEXT) ?: "Tor reported an error"
                    VeilLog.e(VeilLog.TOR, "error broadcast: $detail")
                    val described = describeFailure(detail)
                    failure = if (described == GENERIC_FAILURE) failure ?: described else described
                }
            }
        }
    }

    private fun onStatus(status: String?) {
        VeilLog.d(VeilLog.TOR) { "status broadcast: $status" }
        when (status) {
            TorService.STATUS_STARTING -> state.value = state.value.copy(status = "starting")
            // A preemptive circuit is a milestone, not a readiness gate: the first SOCKS request
            // builds one anyway, so waiting for this event only delays the engine.
            TorService.STATUS_ON -> {
                circuitEstablished = true
                VeilLog.i(VeilLog.TOR, "circuit established")
            }
            TorService.STATUS_OFF -> {
                state.value = state.value.copy(status = "off")
                if (!stopping) failure = failure ?: "Tor stopped while connecting"
            }
            TorService.STATUS_STOPPING -> {
                if (!stopping) failure = failure ?: "Tor shut down while connecting"
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? TorService.LocalBinder)?.service
            VeilLog.d(VeilLog.TOR) { "bound to TorService: ${service != null}" }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            VeilLog.w(VeilLog.TOR, "TorService disconnected")
        }
    }

    suspend fun start(): TorState = withContext(Dispatchers.IO) {
        val startedAt = SystemClock.elapsedRealtime()
        stopping = false
        failure = null
        circuitEstablished = false
        prepareDirectories()
        writeConfiguration()
        registerReceiver()
        state.value = TorState(status = "starting")

        // Binding starts TorService immediately, so wait for a network first: Tor started without
        // one holds its own retry schedule and can stay stuck long after connectivity returns.
        awaitNetwork()

        var lastError: Exception? = null
        for (attempt in 1..START_ATTEMPTS) {
            try {
                val result = withTimeout(ATTEMPT_TIMEOUT_MS) { awaitReady(startedAt) }
                state.value = result
                VeilLog.i(
                    VeilLog.TOR,
                    "Tor ready in ${elapsed(startedAt)} ms after $attempt attempt(s); " +
                        "socks port ${result.socksPort}, onion ${VeilLog.onion(result.onionAddress)}"
                )
                return@withContext result
            } catch (timeout: TimeoutCancellationException) {
                lastError = IllegalStateException(
                    "Tor did not finish bootstrapping within ${ATTEMPT_TIMEOUT_MS / 1000} s",
                    timeout
                )
            } catch (error: Exception) {
                lastError = error
            }
            VeilLog.w(
                VeilLog.TOR,
                "start attempt $attempt/$START_ATTEMPTS failed: ${lastError.message}"
            )
            if (attempt < START_ATTEMPTS) {
                resetAfterFailure()
                delay(RETRY_BACKOFF_MS[attempt - 1])
            }
        }
        throw IllegalStateException(lastError?.message ?: "Tor failed to start", lastError)
    }

    /** One start attempt: bind TorService, then wait for a ready onion service. */
    private suspend fun awaitReady(startedAt: Long): TorState {
        bind()
        val control = awaitControlConnection(startedAt)
        awaitBootstrap(control, startedAt)
        val socksPort = awaitSocksPort()
        val onion = awaitOnionAddress(startedAt)
        return TorState("on", socksPort, onion, 100, "Connected")
    }

    private fun bind() {
        if (bound) return
        bound = context.bindService(
            Intent(context, TorService::class.java), connection, Context.BIND_AUTO_CREATE
        )
        check(bound) { "Could not bind Tor service" }
        VeilLog.i(VeilLog.TOR, "bound Tor service")
    }

    /**
     * Undoes a failed attempt before retrying. Tor leaves a control socket and a data-directory
     * lock behind when it dies during startup, and either one makes the following attempt fail the
     * same way; TorService also has to be unbound, or it keeps the dead instance around.
     */
    private fun resetAfterFailure() {
        runCatching { context.unbindService(connection) }
        bound = false
        service = null
        runCatching { context.stopService(Intent(context, TorService::class.java)) }
        val dataDirectory = File(context.dataDir, "app_TorService/data")
        listOf("ControlSocket", "lock").forEach { name ->
            val stale = File(dataDirectory, name)
            if (stale.exists() && !stale.delete()) {
                VeilLog.w(VeilLog.TOR, "could not clear the stale $name")
            }
        }
        failure = null
        circuitEstablished = false
    }

    fun stop() {
        stopping = true
        failure = null
        if (bound) {
            runCatching { context.unbindService(connection) }
            runCatching { context.stopService(Intent(context, TorService::class.java)) }
            VeilLog.i(VeilLog.TOR, "Tor stopped")
        }
        runCatching { context.unregisterReceiver(receiver) }
        bound = false
        service = null
        state.value = TorState()
    }

    fun reloadClientAuth() {
        synchronized(authLock) {
            val control = service?.torControlConnection ?: return
            control.signal(TorControlCommands.SIGNAL_RELOAD)
            VeilLog.i(VeilLog.TOR, "reloaded client authorization entries")
        }
    }

    /**
     * Tor started on a dead network keeps retrying on its own schedule, which can outlast the Wi-Fi
     * or mobile data it was waiting for. Hold the start briefly for a usable network instead.
     */
    private suspend fun awaitNetwork() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val deadline = SystemClock.elapsedRealtime() + NETWORK_WAIT_MS
        var announced = false
        while (SystemClock.elapsedRealtime() < deadline) {
            val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
            if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) {
                if (announced) VeilLog.i(VeilLog.TOR, "network available")
                return
            }
            if (!announced) {
                VeilLog.w(VeilLog.TOR, "no usable network yet; holding Tor start")
                announced = true
                state.value = state.value.copy(summary = "Waiting for network")
            }
            delay(POLL_INTERVAL_MS)
        }
        VeilLog.w(VeilLog.TOR, "network still unavailable after ${NETWORK_WAIT_MS} ms; starting Tor anyway")
    }

    private suspend fun awaitControlConnection(startedAt: Long): TorControlConnection {
        while (true) {
            throwIfFailed()
            service?.torControlConnection?.let {
                VeilLog.i(VeilLog.TOR, "control port ready after ${elapsed(startedAt)} ms")
                subscribeTorLog(it)
                return it
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    /**
     * Polls `status/bootstrap-phase` instead of waiting for a built circuit. The control port
     * reports progress from the first descriptor fetch, so the first usable moment is bootstrap
     * 100%, several seconds before Tor pre-builds a circuit.
     */
    private suspend fun awaitBootstrap(control: TorControlConnection, startedAt: Long) {
        var lastProgress = -1
        var lastSummary = ""
        var slowWarned = false
        while (true) {
            throwIfFailed()
            val phase = readPhase(control)
            if (phase != null && (phase.progress != lastProgress || phase.summary != lastSummary)) {
                lastProgress = phase.progress
                lastSummary = phase.summary
                VeilLog.i(
                    VeilLog.TOR,
                    "bootstrap ${phase.progress}% (${phase.tag}) ${phase.summary} " +
                        "at ${elapsed(startedAt)} ms"
                )
                state.value = state.value.copy(progress = phase.progress, summary = phase.summary)
            }
            if (phase?.complete == true) {
                VeilLog.i(VeilLog.TOR, "bootstrap complete at ${elapsed(startedAt)} ms")
                return
            }
            // Older or unusual builds may not answer the bootstrap query. Fall back to the circuit
            // event rather than waiting for a timeout that would look like a failure.
            if (phase == null && circuitEstablished && elapsed(startedAt) > FALLBACK_READY_MS) {
                VeilLog.w(VeilLog.TOR, "no bootstrap phase reported; using the established circuit")
                return
            }
            if (!slowWarned && elapsed(startedAt) > SLOW_BOOTSTRAP_MS) {
                slowWarned = true
                VeilLog.w(
                    VeilLog.TOR,
                    "bootstrap is slow after ${SLOW_BOOTSTRAP_MS} ms at ${lastProgress}% " +
                        "(${lastSummary.ifBlank { "no phase" }})"
                )
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    private suspend fun awaitSocksPort(): Int {
        while (true) {
            throwIfFailed()
            val port = service?.socksPort ?: 0
            if (port > 0) return port
            delay(POLL_INTERVAL_MS)
        }
    }

    private suspend fun awaitOnionAddress(startedAt: Long): String {
        val hostname = File(hiddenServiceDirectory, "hostname")
        while (true) {
            throwIfFailed()
            val value = if (hostname.isFile) {
                runCatching { hostname.readText().trim() }.getOrNull()
            } else {
                null
            }
            if (value != null && value.length == 62) {
                VeilLog.i(
                    VeilLog.TOR,
                    "onion service published at ${elapsed(startedAt)} ms (${VeilLog.onion(value)})"
                )
                return value
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    /**
     * Adds Tor's own log events to the status events the library already subscribes to. Early
     * startup problems (bad configuration, unreadable data directory) otherwise surface only as
     * the generic broadcast error "Tor could not start!".
     */
    private fun subscribeTorLog(control: TorControlConnection) {
        runCatching {
            control.addRawEventListener(torLogListener)
            control.setEvents(
                listOf(
                    TorControlCommands.EVENT_STATUS_CLIENT,
                    TorControlCommands.EVENT_NOTICE_MSG,
                    TorControlCommands.EVENT_WARN_MSG,
                    TorControlCommands.EVENT_ERR_MSG
                )
            )
        }.onFailure { VeilLog.w(VeilLog.TOR, "could not subscribe to Tor log events", it) }
    }

    private fun readPhase(control: TorControlConnection): TorBootstrapPhase? = try {
        TorBootstrapPhase.parse(control.getInfo("status/bootstrap-phase"))
    } catch (error: Exception) {
        VeilLog.w(VeilLog.TOR, "bootstrap query failed", error)
        null
    }

    private fun throwIfFailed() {
        failure?.let { throw IllegalStateException(it) }
    }

    private fun registerReceiver() {
        ContextCompat.registerReceiver(
            context, receiver,
            IntentFilter().apply {
                addAction(TorService.ACTION_STATUS)
                addAction(TorService.ACTION_ERROR)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun prepareDirectories() {
        listOf(hiddenServiceDirectory, clientAuthDirectory).forEach { directory ->
            check(directory.mkdirs() || directory.isDirectory)
            directory.setReadable(false, false)
            directory.setWritable(false, false)
            directory.setExecutable(false, false)
            directory.setReadable(true, true)
            directory.setWritable(true, true)
            directory.setExecutable(true, true)
        }
        pruneClientAuth()
    }

    private fun writeConfiguration() {
        val torrc = TorService.getTorrc(context)
        check(torrc.parentFile?.mkdirs() != false || torrc.parentFile?.isDirectory == true)
        val generated = """
            HiddenServiceDir "${hiddenServiceDirectory.absolutePath}"
            HiddenServicePort ${Limits.ONION_PORT} 127.0.0.1:$localPort
            ClientOnionAuthDir "${clientAuthDirectory.absolutePath}"
            SafeSocks 1
            SocksPolicy accept 127.0.0.1:*
            ClientRejectInternalAddresses 1
            SafeLogging 1
            HiddenServiceDirGroupReadable 0
            Sandbox 0
            Log notice stdout
            """.trimIndent() + "\n"
        // Debug-only escape hatch: a torrc at files/torrc-override replaces the generated one, so a
        // configuration can be bisected on the device without rebuilding the app.
        val override = File(context.filesDir, "torrc-override")
        val content = if (BuildConfig.DEBUG && override.isFile) {
            VeilLog.w(VeilLog.TOR, "using files/torrc-override instead of the generated torrc")
            override.readText()
        } else {
            generated
        }
        torrc.writeText(content)
        torrc.setReadable(false, false)
        torrc.setWritable(false, false)
        torrc.setReadable(true, true)
        torrc.setWritable(true, true)
        VeilLog.d(VeilLog.TOR) { "wrote torrc with local port $localPort" }
    }

    /**
     * Tor refuses to start when ClientOnionAuthDir holds two entries for one address, and an entry
     * for the onion service we host ourselves can never be used. The invite flow used to create
     * both, which is what made Veil look connected and then refuse to start; clean the directory
     * before every start instead of trusting what earlier runs left behind.
     */
    private fun pruneClientAuth() {
        val files = clientAuthDirectory.listFiles()?.toList().orEmpty()
        if (files.isEmpty()) return
        val own = runCatching { File(hiddenServiceDirectory, "hostname").readText().trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
        val kept = HashSet<String>()
        var removed = 0
        files.sortedByDescending { it.lastModified() }.forEach { file ->
            val address = runCatching { file.readLines().firstOrNull()?.substringBefore(':')?.trim() }
                .getOrNull()
            val usable = address != null &&
                address.length == 62 &&
                address.endsWith(".onion") &&
                address != own &&
                kept.add(address)
            if (usable) {
                file.setReadable(false, false)
                file.setWritable(false, false)
                file.setReadable(true, true)
                file.setWritable(true, true)
            } else if (file.delete()) {
                removed++
            } else {
                VeilLog.w(VeilLog.TOR, "could not remove a stale client authorization entry")
            }
        }
        if (removed > 0) {
            VeilLog.w(VeilLog.TOR, "removed $removed unusable client authorization entries")
        }
    }

    /**
     * The library reports failures as short broadcast strings; some are generic ("Tor could not
     * start!") while others name the real problem. Turn them into something a person can act on.
     */
    private fun describeFailure(detail: String): String = when {
        detail.startsWith("Bad command flags") -> "Tor rejected its startup configuration"
        detail.startsWith("cannot read") -> "Tor could not create its control socket"
        detail.contains("Could not bind", ignoreCase = true) ->
            "Tor could not open its control port; a previous instance may still be running"
        else -> detail.take(180)
    }

    private val hiddenServiceDirectory get() = File(context.filesDir, "onion_service")

    private fun elapsed(startedAt: Long) = SystemClock.elapsedRealtime() - startedAt

    data class TorState(
        val status: String = "off",
        val socksPort: Int = 0,
        val onionAddress: String? = null,
        val progress: Int = 0,
        val summary: String? = null
    )

    private companion object {
        const val POLL_INTERVAL_MS = 200L
        const val NETWORK_WAIT_MS = 20_000L

        /** Full bootstrap plus onion-service hostname, per attempt. Progress is reported while it runs. */
        const val ATTEMPT_TIMEOUT_MS = 120_000L

        /** A failed start is retried after clearing the state it left behind. */
        const val START_ATTEMPTS = 3

        /** Broadcast the library sends before the real reason; never overwrites a useful message. */
        const val GENERIC_FAILURE = "Tor could not start!"
        val RETRY_BACKOFF_MS = longArrayOf(1_500L, 4_000L)
        const val SLOW_BOOTSTRAP_MS = 30_000L
        const val FALLBACK_READY_MS = 15_000L
    }
}
