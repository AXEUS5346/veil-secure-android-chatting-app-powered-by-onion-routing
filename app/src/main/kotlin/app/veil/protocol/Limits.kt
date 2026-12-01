package app.veil.protocol

object Limits {
    const val PROTOCOL_VERSION = 1
    const val DEVICE_ID = 1
    const val ONION_PORT = 37107
    const val MAX_FRAME_BYTES = 128 * 1024
    const val MAX_MESSAGE_BYTES = 16 * 1024
    const val MAX_MEDIA_BYTES = 50L * 1024 * 1024
    const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
    const val MEDIA_CHUNK_BYTES = 48 * 1024
    const val MAX_MEDIA_DURATION_MILLIS = 15 * 60 * 1000L
    const val MAX_IMAGE_DIMENSION = 8_192
    const val MAX_IMAGE_PIXELS = 8_000_000L
    const val MAX_GROUP_MEMBERS = 8
    const val MAX_DISPLAY_NAME_BYTES = 64
    const val MAX_CLOCK_SKEW_MILLIS = 5 * 60 * 1000L
    const val HANDSHAKE_TIMEOUT_MILLIS = 20_000
    const val SOCKET_IDLE_TIMEOUT_MILLIS = 120_000
    const val MAX_CONCURRENT_CONNECTIONS = 32

    fun validDisplayName(value: String): Boolean =
        value.isNotBlank() &&
            value.toByteArray(Charsets.UTF_8).size <= MAX_DISPLAY_NAME_BYTES &&
            value.none { it.isISOControl() }

    fun validOnionAddress(value: String): Boolean =
        Regex("[a-z2-7]{56}\\.onion").matches(value)

    fun validUserId(value: String): Boolean = try {
        value.length == 43 && Encoding.decodeBase64Url(value).size == 32
    } catch (_: IllegalArgumentException) {
        false
    }
}
