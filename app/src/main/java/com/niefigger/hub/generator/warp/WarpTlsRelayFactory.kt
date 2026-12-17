package com.niefigger.hub.generator.warp

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/**
 * Per-operation, loopback-only transport. Platform TLS still sees the original
 * HTTPS URL, owns SNI and validates the certificate. No TLS termination here.
 */
internal class WarpTlsRelayFactory(private val expectedPort: Int = 443) : SocketFactory(), Closeable {
    private val sockets = mutableSetOf<RelaySocket>()
    private var closed = false

    @Synchronized
    override fun createSocket(): Socket {
        if (closed) throw SocketException("WARP TLS relay closed")
        return RelaySocket(expectedPort).also { sockets.add(it) }
    }

    override fun createSocket(host: String, port: Int): Socket = unsupported()
    override fun createSocket(host: InetAddress, port: Int): Socket = unsupported()
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = unsupported()
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = unsupported()

    override fun close() {
        val snapshot = synchronized(this) {
            closed = true
            sockets.toList().also { sockets.clear() }
        }
        snapshot.forEach { closeQuietly(it) }
    }

    private class RelaySocket(private val expectedPort: Int) : Socket(Proxy.NO_PROXY) {
        private val lock = Any()
        private val resources = mutableListOf<Closeable>()
        private var stopped = false

        private fun <T : Closeable> own(resource: T): T {
            synchronized(lock) {
                if (stopped) {
                    closeQuietly(resource)
                    throw SocketException("WARP TLS relay closed")
                }
                resources.add(resource)
                return resource
            }
        }

        override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            require(timeout >= 0)
            if (endpoint !is InetSocketAddress || endpoint.isUnresolved || endpoint.port != expectedPort)
                throw SocketException("Unsupported WARP TLS relay destination")
            val limit = if (timeout == 0) 20_000 else timeout
            try {
                val upstream = own(Socket(Proxy.NO_PROXY))
                upstream.tcpNoDelay = true
                upstream.connect(endpoint, limit)

                val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
                super.bind(InetSocketAddress(loopback, 0))
                val localPort = localPort
                val listener = own(ServerSocket())
                listener.bind(InetSocketAddress(loopback, 0), 1)
                listener.soTimeout = limit
                super.connect(InetSocketAddress(loopback, listener.localPort), limit)
                // Only accept the connection belonging to our own bound socket.
                val peer = own(listener.accept())
                if (peer.inetAddress != loopback || peer.port != localPort)
                    throw SocketException("Unexpected WARP TLS relay peer")
                listener.close()
                peer.tcpNoDelay = true
                val remaining = AtomicInteger(2)
                fun pump(name: String, from: Socket, to: Socket, first: Boolean) {
                    Thread({
                        try {
                            val input = from.getInputStream()
                            val output = to.getOutputStream()
                            if (first) WarpTlsRecord.forward(input, output) else {
                                input.copyTo(output)
                                output.flush()
                            }
                            to.shutdownOutput()
                        } catch (_: IOException) {
                            closeQuietly(this)
                        } finally {
                            if (remaining.decrementAndGet() == 0) closeQuietly(this)
                        }
                    }, name).apply { isDaemon = true; start() }
                }
                pump("warp-tls-out", peer, upstream, true)
                pump("warp-tls-in", upstream, peer, false)
            } catch (e: Exception) {
                closeQuietly(this)
                throw e
            }
        }

        override fun close() {
            val snapshot = synchronized(lock) {
                if (stopped) return
                stopped = true
                resources.toList().also { resources.clear() }
            }
            try {
                super.close()
            } finally {
                snapshot.forEach { closeQuietly(it) }
            }
        }
    }

    private companion object {
        fun unsupported(): Nothing = throw SocketException("Unsupported WARP TLS relay socket operation")
        fun closeQuietly(resource: Closeable) {
            try { resource.close() } catch (_: IOException) { }
        }
    }
}
