package app.veil.net

/**
 * One `status/bootstrap-phase` sample from the Tor control port, for example
 * `PROGRESS=45 TAG=loading_descriptors SUMMARY="Loading descriptors"`.
 */
data class TorBootstrapPhase(
    val progress: Int,
    val tag: String,
    val summary: String
) {
    val complete: Boolean get() = progress >= 100 || tag == "done"

    companion object {
        private val PROGRESS = Regex("""PROGRESS=(\d{1,3})""")
        private val TAG = Regex("""TAG=([\w-]+)""")
        private val SUMMARY = Regex("""SUMMARY="([^"]*)"""")

        fun parse(info: String?): TorBootstrapPhase? {
            if (info.isNullOrBlank()) return null
            val progress = PROGRESS.find(info)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            return TorBootstrapPhase(
                progress = progress.coerceIn(0, 100),
                tag = TAG.find(info)?.groupValues?.get(1).orEmpty(),
                summary = SUMMARY.find(info)?.groupValues?.get(1).orEmpty()
            )
        }
    }
}
