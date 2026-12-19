package com.niefigger.hub.diagnostics.nfq

import org.junit.Assert.*
import org.junit.Test

class LoopbackIntegrityTest {
    @Test fun knownDigest() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            LoopbackIntegrity.sha("abc".toByteArray()))
    }

    @Test fun repeatedExactLoopbackConnections() {
        val entries = mutableListOf<String>()
        LoopbackIntegrity.reserve().use { server ->
            assertTrue(server.inetAddress.isLoopbackAddress)
            assertEquals(23016, server.localPort)
            assertTrue(LoopbackIntegrity.run(server, log = { entries.add(it); Unit }))
        }
        assertEquals(8, entries.size)
        assertTrue(entries.all { it.contains("SHA256 TX=") && it.substringAfter("SHA256 TX=").substringBefore(" RX=") == it.substringAfter("SHA256 TX=").substringAfter(" RX=") })
    }

    @Test fun cancellationClosesListener() {
        val server = LoopbackIntegrity.reserve()
        assertFalse(LoopbackIntegrity.run(server, { true }) {})
        assertTrue(server.isClosed)
    }

}
