package com.niefigger.hub.generator.warp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class WarpTlsRecordTest {
    private fun hello(): ByteArray {
        val name = "api.devices.cloudflare.com".toByteArray(Charsets.US_ASCII)
        val extension = byteArrayOf(0, 0, 0, (name.size + 5).toByte(),
            0, (name.size + 3).toByte(), 0, 0, name.size.toByte()) + name
        val body = byteArrayOf(3, 3) + ByteArray(32) +
            byteArrayOf(0, 0, 2, 0x13, 1, 1, 0, 0, extension.size.toByte()) + extension
        val payload = byteArrayOf(1, 0, 0, body.size.toByte()) + body
        return byteArrayOf(22, 3, 1, 0, payload.size.toByte()) + payload
    }

    private fun readRecord(input: DataInputStream): ByteArray {
        val header = ByteArray(5).also { input.readFully(it) }
        val size = ((header[3].toInt() and 255) shl 8) or (header[4].toInt() and 255)
        return ByteArray(size).also { input.readFully(it) }
    }

    @Test fun clientHelloReframedWithoutChangingHandshakeAndSplitInsideSni() {
        val original = hello()
        val output = WarpTlsRecord.split(original)
        assertEquals(original.size + 5, output.size)
        val reader = DataInputStream(ByteArrayInputStream(output))
        val left = readRecord(reader)
        val right = readRecord(reader)
        assertArrayEquals(original.copyOfRange(5, original.size), left + right)
        assertTrue(String(left, Charsets.ISO_8859_1).endsWith("api.devices.c"))
        assertTrue(String(right, Charsets.ISO_8859_1).startsWith("loudflare.com"))
        assertEquals(-1, reader.read())
    }

    @Test fun laterRecordsAndNonClientHelloStayUnchanged() {
        val first = hello()
        val later = byteArrayOf(23, 3, 3, 0, 2, 6, 7)
        val output = ByteArrayOutputStream()
        WarpTlsRecord.forward(ByteArrayInputStream(first + later), output)
        assertArrayEquals(WarpTlsRecord.split(first) + later, output.toByteArray())
        assertArrayEquals(later, WarpTlsRecord.split(later))
        assertArrayEquals(first.copyOf(4), WarpTlsRecord.split(first.copyOf(4)))
    }

    @Test fun loopbackRelayForwardsReframedHelloAndResponse() {
        val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        ServerSocket(0, 1, address).use { upstream ->
            upstream.soTimeout = 3000
            val executor = Executors.newSingleThreadExecutor()
            try {
                val observed = executor.submit<ByteArray> {
                    upstream.accept().use { peer ->
                        peer.soTimeout = 3000
                        val input = DataInputStream(peer.getInputStream())
                        val bytes = readRecord(input) + readRecord(input)
                        peer.getOutputStream().write(byteArrayOf(9, 8, 7))
                        peer.getOutputStream().flush()
                        bytes
                    }
                }
                WarpTlsRelayFactory(upstream.localPort).use { factory ->
                    factory.createSocket().use { socket ->
                        socket.soTimeout = 3000
                        socket.connect(InetSocketAddress(address, upstream.localPort), 3000)
                        socket.getOutputStream().write(hello())
                        socket.getOutputStream().flush()
                        val response = ByteArray(3)
                        DataInputStream(socket.getInputStream()).readFully(response)
                        assertArrayEquals(byteArrayOf(9, 8, 7), response)
                        assertArrayEquals(hello().copyOfRange(5, hello().size),
                            observed.get(3, TimeUnit.SECONDS))
                    }
                }
            } finally {
                executor.shutdownNow()
            }
        }
    }
}
