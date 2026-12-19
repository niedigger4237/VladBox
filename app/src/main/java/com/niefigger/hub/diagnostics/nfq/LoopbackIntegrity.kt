package com.niefigger.hub.diagnostics.nfq

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object LoopbackIntegrity {
    const val PORT = 23016
    private val host = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    fun reserve() = ServerSocket().apply {
        try {
            reuseAddress = true
            bind(InetSocketAddress(host, PORT))
            soTimeout = 3000
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun run(server: ServerSocket, stopped: () -> Boolean = { false }, log: (String) -> Unit): Boolean {
        val executor = Executors.newSingleThreadExecutor()
        return try {
            for ((index, size) in listOf(150, 512, 4096, 65536, 150, 512, 4096, 65536).withIndex()) {
                if (stopped()) return false
                val payload = ByteArray(size) { ((it * 31 + index * 17) and 255).toByte() }
                val result = executor.submit<ByteArray> {
                    server.accept().use { peer ->
                        peer.soTimeout = 3000
                        val out = ByteArray(size)
                        val input = peer.getInputStream()
                        var pos = 0
                        while (pos < size) {
                            val n = input.read(out, pos, size - pos)
                            if (n < 0) error("truncated stream")
                            pos += n
                        }
                        check(input.read() == -1) { "extra data" }
                        out
                    }
                }
                Socket().use { client ->
                    client.connect(InetSocketAddress(host, PORT), 3000)
                    client.soTimeout = 3000
                    client.getOutputStream().write(payload)
                    client.shutdownOutput()
                }
                val rx = result.get(4, TimeUnit.SECONDS)
                val txHash = sha(payload)
                val rxHash = sha(rx)
                log("TCP ${index + 1}: TX=$size RX=${rx.size} SHA256 TX=$txHash RX=$rxHash")
                if (!payload.contentEquals(rx) || txHash != rxHash) return false
            }
            true
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
