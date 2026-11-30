package io.nekohasekai.sagernet.fmt.wireguard

import org.junit.Assert.*
import org.junit.Test

class WireGuardCompatibilityTest {
    private val conf = """
        [Interface]
        PrivateKey = test-private
        Address = 10.20.30.2/32
        ListenPort = 51821
        Jc = 4
        Jmin = 40
        Jmax = 70
        [Peer]
        PublicKey = test-public
        Endpoint = example.org:51820
        AllowedIPs = 0.0.0.0/0
        PersistentKeepalive = 0
    """.trimIndent()

    @Test fun awgSingleStackAndListenPortSurviveConfRoundTrip() {
        val bean = WireGuardConf.parse(conf)
        assertTrue(bean.isAmnezia)
        assertEquals("0.0.0.0/0", bean.wgAllowedIps)
        assertEquals(51821, bean.wgListenPort.toInt())
        assertEquals(0, bean.persistentKeepalive.toInt())
        bean.name = "🇨🇭 Test #1"
        val restored = WireGuardConf.parse(WireGuardConf.export(bean))
        assertEquals(bean.name, restored.name)
        assertEquals(bean.wgAllowedIps, restored.wgAllowedIps)
        assertEquals(bean.wgListenPort, restored.wgListenPort)
        assertEquals(bean.persistentKeepalive, restored.persistentKeepalive)
    }

    @Test fun reservedBytesAndRuntimeMapping() {
        assertEquals(listOf(1, 2, 255), reservedBytes("[1, 2, 255]"))
        assertEquals(listOf(1, 2, 255), reservedBytes("AQL/"))
        assertNull(reservedBytes("1, bad, 2, 3"))
        assertNull(reservedBytes("1, 2, 256"))
        assertNull(reservedBytes("1, 2"))
        val bean = WireGuardConf.parse(conf)
        bean.clearAmnezia()
        bean.reserved = "1, 2, 255"
        assertEquals(listOf(1, 2, 255), buildSingBoxEndpointWireguardBean(bean).peers.first().reserved)
        assertEquals(listOf(1, 2, 255), reservedBytes(WireGuardConf.parse(WireGuardConf.export(bean)).reserved))
        bean.reserved = "0, 0, 0"
        assertNull(buildSingBoxEndpointWireguardBean(bean).peers.first().reserved)
        bean.reserved = "1, 2, 256"
        assertTrue(runCatching { buildSingBoxEndpointWireguardBean(bean) }.isFailure)
    }

    @Test fun reservedNeverReachesAmneziaEndpoint() {
        val bean = WireGuardConf.parse(conf)
        assertTrue(bean.isAmnezia)
        bean.reserved = "1, 2, 255" // legacy stored compatibility field
        assertNull(buildSingBoxEndpointWireguardBean(bean).peers.first().reserved)
        assertFalse(WireGuardConf.export(bean).contains("Reserved ="))
        val imported = WireGuardConf.parseWithWarnings(conf.replace("Jc = 4", "Reserved = 1, 2, 255\nJc = 4"))
        assertTrue(imported.bean.isAmnezia)
        assertTrue(imported.bean.reserved.isEmpty())
        assertTrue(imported.warnings.any { it.contains("Reserved ignored") })
    }

    @Test fun reservedSerializesAsNativeJsonArray() {
        val bean = WireGuardConf.parse(conf)
        bean.clearAmnezia()
        bean.reserved = "AQL/"
        fun json() = com.google.gson.JsonParser.parseString(
            com.google.gson.Gson().toJson(mapOf("endpoints" to listOf(buildSingBoxEndpointWireguardBean(bean).asMap())))
        ).asJsonObject.getAsJsonArray("endpoints").first().asJsonObject
            .getAsJsonArray("peers").first().asJsonObject
        assertEquals(listOf(1, 2, 255), json().getAsJsonArray("reserved").map { it.asInt })
        bean.awgJc = 1
        assertFalse(json().has("reserved"))
    }

    @Test fun reservedConfPlacementAndConflicts() {
        val wg = conf.replace("Jc = 4\nJmin = 40\nJmax = 70\n", "")
        val inPeer = wg.replace("[Peer]", "[Peer]\nReserved = AQL/")
        assertEquals(listOf(1, 2, 255), reservedBytes(WireGuardConf.parse(inPeer).reserved))
        val both = inPeer.replace("[Interface]", "[Interface]\nReserved = 1, 2, 255")
        assertEquals(listOf(1, 2, 255), reservedBytes(WireGuardConf.parse(both).reserved))
        assertTrue(runCatching {
            WireGuardConf.parse(both.replace("Reserved = AQL/", "Reserved = 1, 2, 3"))
        }.isFailure)
        val awg = WireGuardConf.parseWithWarnings(conf.replace("[Peer]", "[Peer]\nReserved = invalid"))
        assertTrue(awg.bean.reserved.isEmpty())
        assertTrue(awg.warnings.any { it.contains("Reserved ignored") })
    }

    @Test fun reservedEditorAndExportRejectIncompatibleProfiles() {
        assertNull(wireGuardReservedError("1, 2, 255", "[]"))
        assertNull(wireGuardReservedError("0, 0, 0", "[{}]"))
        assertNotNull(wireGuardReservedError("1, 2, 255", "[{}]"))
        assertNotNull(wireGuardReservedError("1, 2, 256", "[]"))
        val bean = WireGuardConf.parse(conf)
        bean.clearAmnezia()
        bean.reserved = "1\n2\n255"
        assertTrue(WireGuardConf.export(bean).contains("Reserved = 1, 2, 255"))
        bean.reserved = "1, 2, 256"
        assertTrue(runCatching { WireGuardConf.export(bean) }.isFailure)
        bean.reserved = "1, 2, 255"
        bean.wgExtraPeers = "[{}]"
        assertTrue(runCatching { WireGuardConf.export(bean) }.isFailure)
        assertTrue(runCatching { buildSingBoxEndpointWireguardBean(bean) }.isFailure)
    }

    @Test fun automaticMtuUsesOnlyAwgTransportPadding() {
        assertEquals(1408, automaticWireGuardMtu(false, 64))
        assertEquals(1408, automaticWireGuardMtu(true, 0))
        assertEquals(1376, automaticWireGuardMtu(true, 32))
        assertEquals(1280, automaticWireGuardMtu(true, 128))
        assertEquals(1280, automaticWireGuardMtu(true, 65535))
        val bean = WireGuardConf.parse(conf)
        assertEquals(1280, effectiveWireGuardMtu(bean))
        bean.mtu = 1300
        bean.awgS4 = 32
        assertEquals(1300, buildSingBoxEndpointWireguardBean(bean).mtu.toInt())
        bean.mtu = 0
        assertEquals(1376, buildSingBoxEndpointWireguardBean(bean).mtu.toInt())
        assertEquals(1376, WireGuardConf.parse(WireGuardConf.export(bean)).mtu.toInt())
        assertEquals(0, bean.clone().mtu.toInt())
        bean.clearAmnezia()
        assertEquals(1408, buildSingBoxEndpointWireguardBean(bean).mtu.toInt())
    }

    @Test fun runtimeHonorsConfiguredPeerSettings() {
        val bean = WireGuardConf.parse(conf)
        val endpoint = buildSingBoxEndpointWireguardBean(bean, fastHandshakeRetry = true)
        assertEquals(listOf("0.0.0.0/0"), endpoint.peers.first().allowed_ips)
        assertEquals(51821, endpoint._hack_config_map["listen_port"])
        assertEquals(0, endpoint.peers.first().persistent_keepalive_interval ?: 0)
        assertEquals("2", endpoint.amnezia.rekey_timeout)
        bean.persistentKeepalive = 15
        bean.awgRekeyTimeout = "5"
        val explicit = buildSingBoxEndpointWireguardBean(bean, fastHandshakeRetry = true)
        assertEquals(15, explicit.peers.first().persistent_keepalive_interval)
        assertEquals("5", explicit.amnezia.rekey_timeout)
    }
}
