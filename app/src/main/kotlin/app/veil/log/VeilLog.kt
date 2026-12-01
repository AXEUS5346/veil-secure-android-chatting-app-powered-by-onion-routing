package app.veil.log

import android.util.Log
import app.veil.BuildConfig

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

    fun d(category: String, message: () -> String) {
        if (isDebug) Log.d(tag(category), message())
    }

    fun i(category: String, message: String) {
        Log.i(tag(category), message)
    }

    fun w(category: String, message: String, error: Throwable? = null) {
        if (error == null) Log.w(tag(category), message) else Log.w(tag(category), message, error)
    }

    fun e(category: String, message: String, error: Throwable? = null) {
        if (error == null) Log.e(tag(category), message) else Log.e(tag(category), message, error)
    }

    /** Short, non-identifying form of an onion address for logs. */
    fun onion(address: String?): String = address?.take(8)?.let { "$it…" } ?: "none"

    private fun tag(category: String) = "Veil/$category"
}
