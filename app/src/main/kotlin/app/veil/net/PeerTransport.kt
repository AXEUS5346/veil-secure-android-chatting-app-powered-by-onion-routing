package app.veil.net

import app.veil.protocol.ContactCard
import app.veil.protocol.WireFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface PeerTransport {
    data class PeerState(
        val userId: String,
        val connected: Boolean,
        val reconnecting: Boolean = false,
        val lastError: String? = null
    )

    val states: StateFlow<Map<String, PeerState>>
    var listener: (suspend (senderId: String, frame: WireFrame.Decoded) -> Unit)?

    fun start()
    fun stop()
    fun connect(card: ContactCard)
    fun disconnect(userId: String)
    fun isConnected(userId: String): Boolean
    fun send(userId: String, kind: Int, ciphertext: ByteArray): Boolean
}

abstract class StatefulPeerTransport : PeerTransport {
    protected val mutableStates = MutableStateFlow<Map<String, PeerTransport.PeerState>>(emptyMap())
    override val states: StateFlow<Map<String, PeerTransport.PeerState>> = mutableStates.asStateFlow()

    protected fun update(state: PeerTransport.PeerState) {
        mutableStates.value = mutableStates.value + (state.userId to state)
    }

    protected fun remove(userId: String) {
        mutableStates.value = mutableStates.value - userId
    }
}
