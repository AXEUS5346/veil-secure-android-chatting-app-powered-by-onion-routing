package app.veil.engine

import app.veil.net.PeerTransport

data class EngineStatus(
    val running: Boolean = false,
    val tor: String = "off",
    val onionAddress: String? = null,
    val peers: Map<String, PeerTransport.PeerState> = emptyMap(),
    val lastError: String? = null,
    /** Bootstrap progress reported by Tor, 0-100. */
    val torProgress: Int = 0,
    /** Tor's own description of the current bootstrap step, when it has one. */
    val torSummary: String? = null
)
