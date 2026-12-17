package com.niefigger.hub.fmt.wireguard

import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.parseUniversal
import com.niefigger.hub.fmt.toUniversalLink
import org.junit.Assert.*
import org.junit.Test

class ProtonTCPTransportTest {
    private fun bean() = WireGuardBean().apply {
        initializeDefaultValues()
        serverAddress = "192.0.2.1"
        serverPort = 443
        privateKey = "fixture-private"
        peerPublicKey = "fixture-public"
        localAddress = "10.2.0.2/32"
        wgTransport = "proton_tcp"
    }

    @Test fun storageCloneAndSnRetainTransport() {
        val source = bean()
        for (restored in listOf(source.clone(), KryoConverters.wireguardDeserialize(KryoConverters.serialize(source)),
            parseUniversal(source.toUniversalLink()) as WireGuardBean)) {
            assertEquals("proton_tcp", restored.wgTransport)
            assertEquals("proton_tcp", buildSingBoxEndpointWireguardBean(restored).asMap()["transport"])
            assertEquals(443, restored.serverPort.toInt())
        }
    }

    @Test fun oldUdpShapeAndPortAreUnchanged() {
        for (mode in listOf("", "udp")) {
            val source = bean().apply { wgTransport = mode; serverPort = 51820 }
            val endpoint = buildSingBoxEndpointWireguardBean(source)
            assertFalse(endpoint.asMap().containsKey("transport"))
            assertEquals(51820, endpoint.peers.first().port.toInt())
        }
    }

    @Test fun unsupportedOptionsAreRejected() {
        val edits: List<WireGuardBean.() -> Unit> = listOf(
            { awgJc = 1 }, { wgListenPort = 1234 }, { reserved = "AQL/" },
            { wgExtraPeers = "[{}]" }, { serverAddress = "example.org" },
            { serverAddress = "0.0.0.0" }, { serverAddress = "::" },
            { serverPort = 0 }, { wgTransport = "tcp" }
        )
        for (edit in edits) assertTrue(runCatching { buildSingBoxEndpointWireguardBean(bean().apply(edit)) }.isFailure)
        assertEquals("proton_tcp", buildSingBoxEndpointWireguardBean(bean().apply {
            serverAddress = "2001:db8::1"; reserved = "0,0,0"; wgExtraPeers = "[]"
        }).transport)
    }

    @Test fun standardConfCannotSilentlyLoseTcp() {
        assertTrue(runCatching { WireGuardConf.export(bean()) }.isFailure)
        val source = bean().apply { wgTransport = "" }
        assertEquals("", WireGuardConf.parse(WireGuardConf.export(source)).wgTransport)
    }
}
