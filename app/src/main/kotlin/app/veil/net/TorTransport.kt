package app.veil.net

import app.veil.log.VeilLog
import app.veil.protocol.ContactCard
import app.veil.protocol.Encoding
import app.veil.protocol.Limits
import app.veil.protocol.WireFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

class TorTransport(
    private val localPort: Int,
    private val socksPortProvider: () -> Int
) : StatefulPeerTransport() {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // One peer can be reachable in both directions at once: it may dial us at the same moment we
    // dial it. Keeping a single entry per peer made the second connection close the first, which
    // silently dropped pairing requests and their answers.
    private val outbound = ConcurrentHashMap<String, Connection>()
    private val inbound = ConcurrentHashMap<String, Connection>()
    private val limit = Semaphore(Limits.MAX_CONCURRENT_CONNECTIONS)
    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null

    /** Tor's torrc forwards the onion service to 127.0.0.1, never to the IPv6 loopback. */
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    override var listener: (suspend (String, WireFrame.Decoded) -> Unit)? = null

    override fun start() {
        check(running.compareAndSet(false, true)) { "Transport already running" }
        if (!scope.isActive) scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val socket = ServerSocket()
        socket.reuseAddress = true
        // The onion service forwards to 127.0.0.1, so the listener must be there and not on ::1.
        socket.bind(java.net.InetSocketAddress(loopback, localPort))
        server = socket
        scope.launch { acceptLoop(socket) }
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        server?.close()
        server = null
        outbound.values.forEach { it.close() }
        outbound.clear()
        inbound.values.forEach { it.close() }
        inbound.clear()
        mutableStates.value = emptyMap()
        scope.cancel()
    }

    override fun connect(card: ContactCard) {
        check(Limits.validOnionAddress(card.onionAddress))
        if (isConnected(card.userId) || !running.get()) return
        scope.launch {
            if (!limit.tryAcquire()) {
                VeilLog.w(VeilLog.TRANSPORT, "connect refused: connection limit reached")
                update(PeerTransport.PeerState(card.userId, false, true, "Connection limit reached"))
                return@launch
            }
            var socket: Socket? = null
            try {
                update(PeerTransport.PeerState(card.userId, false, true))
                VeilLog.d(VeilLog.TRANSPORT) {
                    "connecting to ${VeilLog.onion(card.onionAddress)} over port ${socksPortProvider()}"
                }
                socket = Socks5Socket.connect(socksPortProvider(), card.onionAddress, Limits.ONION_PORT)
                configure(socket)
                val connection = Connection(card.userId, socket)
                val existing = outbound.putIfAbsent(card.userId, connection)
                if (existing != null) {
                    connection.close()
                    return@launch
                }
                update(PeerTransport.PeerState(card.userId, true))
                VeilLog.i(
                    VeilLog.TRANSPORT,
                    "connected to ${VeilLog.onion(card.onionAddress)}"
                )
                readLoop(connection)
            } catch (error: Exception) {
                socket?.closeQuietly()
                outbound.remove(card.userId)?.close()
                VeilLog.w(
                    VeilLog.TRANSPORT,
                    "connect to ${VeilLog.onion(card.onionAddress)} failed: ${error.safeMessage()}",
                    error
                )
                update(PeerTransport.PeerState(card.userId, false, true, error.safeMessage()))
            } finally {
                limit.release()
            }
        }
    }

    override fun disconnect(userId: String) {
        outbound.remove(userId)?.close()
        inbound.remove(userId)?.close()
        update(PeerTransport.PeerState(userId, false, false))
    }

    override fun isConnected(userId: String): Boolean =
        live(outbound[userId]) != null || live(inbound[userId]) != null

    private fun live(connection: Connection?): Connection? =
        connection?.takeIf { !it.closed.get() }

    /** Whichever side of the peer has a usable socket; outgoing first so replies reuse a dial. */
    private fun connectionFor(userId: String): Connection? =
        live(outbound[userId]) ?: live(inbound[userId])

    override fun send(userId: String, kind: Int, ciphertext: ByteArray): Boolean {
        val connection = connectionFor(userId) ?: run {
            VeilLog.w(VeilLog.TRANSPORT, "send without a connection; the peer is not connected")
            return false
        }
        if (connection.closed.get()) {
            VeilLog.w(VeilLog.TRANSPORT, "send on a closed connection")
            return false
        }
        return try {
            val frame = WireFrame.encode(kind, Encoding.decodeBase64Url(userId), ciphertext)
            synchronized(connection.output) {
                connection.output.write(frame)
                connection.output.flush()
            }
            true
        } catch (error: IOException) {
            VeilLog.w(VeilLog.TRANSPORT, "write to the peer failed", error)
            connection.close()
            false
        }
    }

    private suspend fun acceptLoop(serverSocket: ServerSocket) {
        while (running.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                continue
            }
            if (!limit.tryAcquire()) {
                socket.closeQuietly()
                continue
            }
            scope.launch {
                try {
                    configure(socket)
                    socket.soTimeout = Limits.HANDSHAKE_TIMEOUT_MILLIS
                    val input = DataInputStream(socket.getInputStream())
                    val first = WireFrame.decode(input)
                    val userId = Encoding.base64Url(first.senderId)
                    check(Limits.validUserId(userId))
                    val connection = Connection(userId, socket, input)
                    // Replace only a dead inbound socket; a live one from the same peer is kept.
                    inbound.put(userId, connection)?.takeIf { it.closed.get() }?.close()
                    socket.soTimeout = Limits.SOCKET_IDLE_TIMEOUT_MILLIS.toInt()
                    update(PeerTransport.PeerState(userId, true))
                    dispatch(userId, first)
                    readLoop(connection)
                } catch (error: Exception) {
                    socket.closeQuietly()
                } finally {
                    limit.release()
                }
            }
        }
    }

    private suspend fun readLoop(connection: Connection) {
        try {
            while (running.get() && !connection.closed.get()) {
                val frame = WireFrame.decode(connection.input)
                dispatch(connection.userId, frame)
            }
        } catch (_: EOFException) {
        } catch (_: IOException) {
        } catch (_: Exception) {
        } finally {
            connection.close()
            outbound.remove(connection.userId, connection)
            inbound.remove(connection.userId, connection)
            if (!isConnected(connection.userId)) {
                update(PeerTransport.PeerState(connection.userId, false, true))
            }
        }
    }

    private suspend fun dispatch(userId: String, frame: WireFrame.Decoded) {
        check(Encoding.base64Url(frame.senderId) == userId)
        listener?.invoke(userId, frame)
    }

    private fun configure(socket: Socket) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.soTimeout = Limits.SOCKET_IDLE_TIMEOUT_MILLIS.toInt()
    }

    private fun Throwable.safeMessage(): String = when (this) {
        is IOException -> "Tor connection failed"
        is IllegalArgumentException -> "Invalid connection parameters"
        else -> "Connection failed"
    }

    private class Connection(
        val userId: String,
        private val socket: Socket,
        input: DataInputStream? = null
    ) {
        val input = input ?: DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        val closed = AtomicBoolean(false)
        fun close() {
            if (closed.compareAndSet(false, true)) socket.closeQuietly()
        }
    }
}
