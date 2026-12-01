package app.veil.log

import android.util.Log
import app.veil.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single logging entry point. Categories keep logcat filterable, e.g. `adb logcat -s 'Veil-*'`.
 *
 * Debug records are dropped in release builds; warnings and errors are always recorded. Callers
 * must never pass message bodies, keys or full onion addresses. Pass addresses through [onion],
 * which keeps a short prefix so two peers can still be told apart in a log.
 */
object VeilLog {
    const val TOR = "tor"
    const val SERVICE = "service"
    const val ENGINE = "engine"
    const val TRANSPORT = "transport"
    const val NOTIFICATIONS = "notifications"
    const val UI = "ui"

    val isDebug: Boolean get() = BuildConfig.DEBUG

    private const val MAX_FILE_BYTES = 512L * 1024
    private val fileLock = Any()
    private val clock = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile private var logFile: File? = null

    /**
     * Starts the rolling on-device log. Logcat is wiped whenever the buffer rotates or the phone
     * reboots, which leaves nothing to read after a failure the user noticed minutes later; this
     * file survives that and is readable with `adb shell run-as <pkg> cat files/log/veil.log`.
     * Content rules are unchanged: no bodies, keys, invite tokens or full onion addresses.
     */
    fun installFileLog(directory: File) {
        runCatching {
            if (!directory.isDirectory) directory.mkdirs()
            logFile = File(directory, "veil.log")
        }.onFailure { Log.w(tag("log"), "could not prepare the log file", it) }
    }

    fun d(category: String, message: () -> String) {
        if (!isDebug) return
        val text = message()
        Log.d(tag(category), text)
        write("D", category, text)
    }

    fun i(category: String, message: String) {
        Log.i(tag(category), message)
        write("I", category, message)
    }

    fun w(category: String, message: String, error: Throwable? = null) {
        if (error == null) Log.w(tag(category), message) else Log.w(tag(category), message, error)
        write("W", category, message + describe(error))
    }

    fun e(category: String, message: String, error: Throwable? = null) {
        if (error == null) Log.e(tag(category), message) else Log.e(tag(category), message, error)
        write("E", category, message + describe(error))
    }

    private fun describe(error: Throwable?): String =
        error?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: ""

    private fun write(level: String, category: String, message: String) {
        val file = logFile ?: return
        val line = "${clock.format(Date())} $level/$category: $message" + "\n"
        synchronized(fileLock) {
            runCatching {
                if (file.length() > MAX_FILE_BYTES) {
                    val previous = File(file.parentFile, "veil.log.1")
                    previous.delete()
                    file.renameTo(previous)
                }
                file.appendText(line)
            }
        }
    }

    /** Short, non-identifying form of an onion address for logs. */
    fun onion(address: String?): String = address?.take(8)?.let { "$it…" } ?: "none"

    private fun tag(category: String) = "Veil/$category"
}
