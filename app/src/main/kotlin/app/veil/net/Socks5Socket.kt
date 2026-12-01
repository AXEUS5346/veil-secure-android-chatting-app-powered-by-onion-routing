package app.veil.net

import app.veil.protocol.Limits
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

object Socks5Socket {
    /**
     * SOCKS5 reply codes as tor reports them. Code 4 is the common one for a v3 onion that is not
     * currently published, code 5 for a service that is up but refusing the connection.
     */
    private fun socksReason(code: Int): String = when (code) {
        1 -> "general Tor failure"
        2 -> "connection not allowed by Tor policy"
        3 -> "the Tor network is unreachable"
        4 -> "the peer is offline, or that onion service no longer exists"
        5 -> "the peer refused the connection"
        6 -> "the peer unreachable (expired circuit)"
        7 -> "the peer does not support the command"
        8 -> "the peer rejected the address type"
        else -> "Tor error $code"
    }

    /**
     * Tor listens on 127.0.0.1. [InetAddress.getLoopbackAddress] can answer ::1, and connecting
     * there fails with ECONNREFUSED on devices where IPv6 loopback exists but nothing listens.
     */
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    fun connect(proxyPort: Int, onionAddress: String, onionPort: Int, timeoutMillis: Int = 30_000): Socket {
        require(proxyPort in 1..65535 && onionPort in 1..65535)
        require(Limits.validOnionAddress(onionAddress))
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(loopback, proxyPort), timeoutMillis)
            socket.soTimeout = timeoutMillis
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())

            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            val greeting = ByteArray(2)
            input.readFully(greeting)
            if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) throw IOException("SOCKS5 authentication failed")

            val host = onionAddress.toByteArray(Charsets.US_ASCII)
            output.writeByte(5)
            output.writeByte(1)
            output.writeByte(0)
            output.writeByte(3)
            output.writeByte(host.size)
            output.write(host)
            output.writeShort(onionPort)
            output.flush()

            val response = ByteArray(4)
            input.readFully(response)
            if (response[0].toInt() != 5 || response[1].toInt() != 0) {
                throw IOException("Tor could not reach the peer: ${socksReason(response[1].toInt() and 0xff)}")
            }
            when (response[3].toInt() and 0xff) {
                1 -> skip(input, 4)
                4 -> skip(input, 16)
                3 -> {
                    val length = input.readUnsignedByte()
                    skip(input, length)
                }
                else -> throw IOException("Invalid SOCKS5 response")
            }
            skip(input, 2)
            socket.soTimeout = 0
            return socket
        } catch (error: Exception) {
            socket.closeQuietly()
            throw error
        }
    }

    private fun skip(input: DataInputStream, count: Int) {
        var remaining = count
        val buffer = ByteArray(256)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(remaining, buffer.size))
            if (read < 0) throw IOException("Truncated SOCKS5 response")
            remaining -= read
        }
    }
}

internal fun Socket.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
    }
}
