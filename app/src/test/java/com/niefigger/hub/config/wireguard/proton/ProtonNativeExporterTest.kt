package com.niefigger.hub.config.wireguard.proton

import org.json.JSONObject
import com.niefigger.hub.fmt.wireguard.ProtonTcpJson
import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean
import org.junit.Assert.*
import org.junit.Test
import com.niefigger.hub.config.wireguard.proton.ProtonEndpointCatalog as Catalog

class ProtonNativeExporterTest {
    private val privateKey = "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc="
    private val publicKey = "CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg="
    private val source = """
        [Interface]
        PrivateKey = $privateKey
        Address = 10.2.0.2/32, fd00::2/128
        DNS = 10.2.0.1, fd00::1
        MTU = 1280
        [Peer]
        PublicKey = $publicKey
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 192.0.2.1:51820
        PersistentKeepalive = 17
    """.trimIndent()
    private val config = ProtonParser.parse(ProtonParser.Source("fixture.conf", source))
    private val records = listOf(Catalog.Record("192.0.2.1", publicKey, true,
        mapOf(Catalog.Transport.TCP to Catalog.Entry("198.51.100.1", listOf(443)),
            Catalog.Transport.STEALTH to Catalog.Entry("198.51.100.2", listOf(8443)))))
    private fun export(t: Catalog.Transport, c: ProtonParser.Config = config,
                       rows: List<Catalog.Record> = records, ports: List<Int> = emptyList()) =
        ProtonNativeExporter.export(c, rows, t, ports)

    @Test fun nativeTransportsAndAddresses() {
        for ((transport, name, address, port) in listOf(
            Expected(Catalog.Transport.UDP, "", "192.0.2.1", 51820),
            Expected(Catalog.Transport.TCP, "proton_tcp", "198.51.100.1", 443),
            Expected(Catalog.Transport.TCP_BYEDPI, "proton_tcp_byedpi", "198.51.100.1", 443),
            Expected(Catalog.Transport.STEALTH, "proton_stealth", "198.51.100.2", 8443))) {
            val endpoint = JSONObject(export(transport, ports = listOf(51820)).endpointJson)
            assertEquals("wireguard", endpoint.getString("type"))
            assertEquals(name, endpoint.optString("transport"))
            val peer = endpoint.getJSONArray("peers").getJSONObject(0)
            assertEquals(address, peer.getString("address"))
            assertEquals(port, peer.getInt("port"))
            assertEquals(transport == Catalog.Transport.STEALTH, endpoint.has("proton_stealth_server_name"))
        }
    }
    @Test fun byedpiRequiresCatalogTcpEntry() {
        assertTrue(runCatching { export(Catalog.Transport.TCP_BYEDPI, rows = emptyList()) }.isFailure)
        assertTrue(runCatching { export(Catalog.Transport.TCP_BYEDPI, rows = records.map { it.copy(entries = emptyMap()) }) }.isFailure)
    }
    @Test fun byedpiStrategyExportIsIsolated() {
        for (strategy in listOf("baseline", "split", "split_multi", "adaptive")) {
            val result = ProtonNativeExporter.export(config, emptyList(), Catalog.Transport.TCP_BYEDPI,
                selectedPort = 443, manualHost = "198.51.100.20", tcpStrategy = strategy)
            assertEquals(strategy, JSONObject(result.endpointJson).getString("proton_tcp_byedpi_strategy"))
        }
        assertTrue(runCatching { ProtonNativeExporter.export(config, emptyList(), Catalog.Transport.TCP_BYEDPI,
            selectedPort = 443, manualHost = "198.51.100.20", tcpStrategy = "fake") }.isFailure)
        assertTrue(runCatching { ProtonNativeExporter.export(config, records, Catalog.Transport.TCP,
            selectedPort = 443, tcpStrategy = "adaptive") }.isFailure)
    }

    @Test fun byedpiManualExportWithoutCatalogPreservesProfile() {
        val output = ProtonNativeExporter.export(config, emptyList(), Catalog.Transport.TCP_BYEDPI,
            selectedPort = 443, manualHost = "198.51.100.20")
        val node = JSONObject(output.endpointJson)
        val peer = node.getJSONArray("peers").getJSONObject(0)
        assertEquals("proton_tcp_byedpi", node.getString("transport"))
        assertEquals("198.51.100.20", peer.getString("address"))
        assertEquals(443, peer.getInt("port"))
        assertEquals(config.privateKey, node.getString("private_key"))
        assertEquals(config.publicKey, peer.getString("public_key"))
        assertEquals(config.dns, output.sourceDns)
        val batch = ProtonNativeExporter.convert(listOf(ProtonParser.Source("fixture.conf", source)),
            emptyList(), Catalog.Transport.TCP_BYEDPI, 8443, manualHost = "[2001:db8::20]")
        assertEquals(1, batch.outputs.size)
        assertTrue(batch.errors.isEmpty())
        val exported = JSONObject(batch.outputs.single().text).getJSONArray("endpoints").getJSONObject(0)
        assertEquals("2001:db8::20", exported.getJSONArray("peers").getJSONObject(0).getString("address"))
        assertEquals(8443, exported.getJSONArray("peers").getJSONObject(0).getInt("port"))
    }

    @Test fun byedpiManualEndpointRejectsInvalidAndDoesNotAffectOtherModes() {
        for (host in listOf("", "example.com", "192.0.2.999", "192.0.2.1:443", "0.0.0.0", "::", "0:0:0:0:0:0:0:0", "fe80::1%wlan0")) {
            assertFalse(ProtonNativeExporter.validManualTcpEndpoint(host, 443))
            assertTrue(runCatching { ProtonNativeExporter.export(config, emptyList(), Catalog.Transport.TCP_BYEDPI,
                selectedPort = 443, manualHost = host) }.isFailure)
        }
        for (port in listOf(null, 0, 65536)) {
            assertFalse(ProtonNativeExporter.validManualTcpEndpoint("192.0.2.1", port))
        }
        for (transport in listOf(Catalog.Transport.UDP, Catalog.Transport.TCP, Catalog.Transport.STEALTH)) {
            assertTrue(runCatching { ProtonNativeExporter.export(config, emptyList(), transport,
                selectedPort = 443, manualHost = "192.0.2.1") }.isFailure)
        }
        assertTrue(runCatching { ProtonNativeExporter.export(config, records, Catalog.Transport.TCP_BYEDPI,
            selectedPort = 443, manualHost = "192.0.2.1") }.isFailure)
        assertTrue(runCatching { ProtonNativeExporter.convert(List(2) { ProtonParser.Source("fixture.conf", source) },
            emptyList(), Catalog.Transport.TCP_BYEDPI, 443, manualHost = "192.0.2.1") }.isFailure)
    }

    private data class Expected(val transport: Catalog.Transport, val name: String, val address: String, val port: Int)

    @Test fun preservesProfileFieldsAndDnsSeparately() {
        val output = export(Catalog.Transport.STEALTH)
        val endpoint = JSONObject(output.endpointJson)
        val peer = endpoint.getJSONArray("peers").getJSONObject(0)
        assertEquals(config.privateKey, endpoint.getString("private_key"))
        assertEquals(config.publicKey, peer.getString("public_key"))
        assertEquals(1280, endpoint.getInt("mtu"))
        assertEquals(17, peer.getInt("persistent_keepalive_interval"))
        assertEquals(2, endpoint.getJSONArray("address").length())
        assertEquals("fd00::2/128", endpoint.getJSONArray("address").getString(1))
        assertEquals("::/0", peer.getJSONArray("allowed_ips").getString(1))
        assertEquals(config.dns, output.sourceDns)
        assertFalse(endpoint.has("dns"))
        val fragment = JSONObject(output.configFragment())
        val dns = fragment.getJSONObject("dns")
        val servers = dns.getJSONArray("servers")
        assertEquals(2, servers.length())
        assertEquals("10.2.0.1", servers.getJSONObject(0).getString("server"))
        assertEquals("fd00::1", servers.getJSONObject(1).getString("server"))
        assertEquals(endpoint.getString("tag"), servers.getJSONObject(0).getString("detour"))
        assertEquals("proton-dns-1", dns.getString("final"))
        assertEquals("auto", endpoint.getString("proton_stealth_server_name"))
        assertFalse(output.toString().contains(privateKey))
    }
    @Test fun preservesExplicitPresharedKeyAndZeroKeepalive() {
        val c = config.copy(presharedKey = publicKey, keepalive = 0)
        val peer = JSONObject(export(Catalog.Transport.TCP, c).endpointJson)
            .getJSONArray("peers").getJSONObject(0)
        assertEquals(publicKey, peer.getString("pre_shared_key"))
        assertEquals(0, peer.getInt("persistent_keepalive_interval"))
    }
    @Test fun missingValuesUseCoreDefaultsAndDoNotInventDns() {
        val output = export(Catalog.Transport.TCP, config.copy(mtu = null, keepalive = null, dns = emptyList()))
        val endpoint = JSONObject(output.endpointJson)
        assertEquals(1408, endpoint.getInt("mtu"))
        assertEquals(0, endpoint.getJSONArray("peers").getJSONObject(0).getInt("persistent_keepalive_interval"))
        assertFalse(JSONObject(output.configFragment()).has("dns"))
    }
    @Test fun unresolvedAndAwgProfilesAreRejected() {
        for (c in listOf(config.copy(host = "203.0.113.1"), config.copy(awg = mapOf("jc" to "4")))) {
            assertTrue(runCatching { export(Catalog.Transport.STEALTH, c) }.isFailure)
        }
        assertTrue(runCatching { export(Catalog.Transport.STEALTH, rows = emptyList()) }.isFailure)
    }
    @Test fun batchKeepsValidProfilesAndReportsFailuresWithoutCredentials() {
        val input = listOf(ProtonParser.Source("a.conf", source),
            ProtonParser.Source("bad.conf", "invalid"),
            ProtonParser.Source("duplicate.conf", source),
            ProtonParser.Source("a.conf", source.replace("MTU = 1280", "MTU = 1300")))
        val batch = ProtonNativeExporter.convert(input, records, Catalog.Transport.STEALTH)
        assertEquals(listOf("proton-native-1.json", "proton-native-4.json"), batch.outputs.map { it.fileName })
        assertEquals(2, batch.errors.size)
        assertFalse(batch.errors.joinToString().contains(privateKey))
        val endpoint = JSONObject(batch.outputs.last().text).getJSONArray("endpoints").getJSONObject(0)
        assertEquals(1300, endpoint.getInt("mtu"))
    }

    @Test fun batchCancellationIsNotSwallowed() {
        var checks = 0
        assertTrue(runCatching {
            ProtonNativeExporter.convert(listOf(ProtonParser.Source("a.conf", source)), records, Catalog.Transport.TCP) {
                if (++checks == 2) throw java.util.concurrent.CancellationException()
            }
        }.exceptionOrNull() is java.util.concurrent.CancellationException)
    }

    @Test fun generatedEndpointsImportIntoEditableBeansAndReexport() {
        for (transport in Catalog.Transport.values()) {
            val output = export(transport, ports = listOf(51820))
            val node = JSONObject(output.endpointJson)
            val bean = ProtonTcpJson.parseGenerated(node)
            val restored = buildSingBoxEndpointWireguardBean(bean)
            assertEquals(node.optString("transport"), bean.wgTransport)
            assertEquals(config.privateKey, bean.privateKey)
            assertEquals(config.publicKey, bean.peerPublicKey)
            assertEquals(1280, bean.mtu)
            assertEquals(17, bean.persistentKeepalive)
            val json = JSONObject(com.niefigger.hub.util.JavaUtil.gson.toJson(restored.asMap()))
            val expectedPeer = node.getJSONArray("peers").getJSONObject(0)
            val actualPeer = json.getJSONArray("peers").getJSONObject(0)
            for (field in listOf("address", "port", "public_key", "allowed_ips", "persistent_keepalive_interval"))
                assertEquals(expectedPeer.get(field).toString(), actualPeer.get(field).toString())
            assertEquals(node.getJSONArray("address").toString(), json.getJSONArray("address").toString())
        }
    }

    @Test fun unspecifiedEndpointIsRejected() {
        val rows = listOf(Catalog.Record("192.0.2.1", publicKey, true,
            mapOf(Catalog.Transport.STEALTH to Catalog.Entry("0.0.0.0", listOf(443)))))
        assertTrue(runCatching { export(Catalog.Transport.STEALTH, rows = rows) }.isFailure)
    }

    @Test fun warpChainWithoutCatalogUsesSourceEndpointAndPort() {
        val output = ProtonNativeExporter.exportForWarpChain(config, emptyList())
        val endpoint = JSONObject(output.endpointJson)
        val peer = endpoint.getJSONArray("peers").getJSONObject(0)
        assertFalse(endpoint.has("transport"))
        assertEquals(config.host, peer.getString("address"))
        assertEquals(config.port, peer.getInt("port"))
        assertEquals(config.privateKey, endpoint.getString("private_key"))
        assertEquals(config.publicKey, peer.getString("public_key"))
        assertEquals(config.dns, output.sourceDns)
        val override = ProtonNativeExporter.exportForWarpChain(config, emptyList(), 2408)
        assertEquals(2408, JSONObject(override.endpointJson).getJSONArray("peers").getJSONObject(0).getInt("port"))
    }

    @Test fun warpChainCatalogStillChecksMatchAndUsesOriginalPortWhenUnspecified() {
        val output = ProtonNativeExporter.exportForWarpChain(config, records)
        assertEquals(config.port, JSONObject(output.endpointJson).getJSONArray("peers").getJSONObject(0).getInt("port"))
        assertTrue(runCatching {
            ProtonNativeExporter.exportForWarpChain(config.copy(host = "203.0.113.1"), records)
        }.isFailure)
        assertTrue(runCatching {
            ProtonNativeExporter.exportForWarpChain(config, records.map { it.copy(online = false) })
        }.isFailure)
        assertTrue(runCatching {
            ProtonNativeExporter.exportForWarpChain(config.copy(awg = mapOf("jc" to "4")), emptyList())
        }.isFailure)
        assertTrue(runCatching {
            ProtonNativeExporter.exportForWarpChain(config, emptyList(), 0)
        }.isFailure)
        assertTrue(runCatching { export(Catalog.Transport.TCP, rows = emptyList()) }.isFailure)
    }

}
