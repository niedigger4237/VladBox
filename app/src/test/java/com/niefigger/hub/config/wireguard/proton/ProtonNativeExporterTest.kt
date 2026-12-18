package com.niefigger.hub.config.wireguard.proton

import org.json.JSONObject
import com.niefigger.hub.fmt.wireguard.ProtonTcpJson
import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean
import org.junit.Assert.*
import org.junit.Test
import com.niefigger.hub.config.wireguard.proton.ProtonEndpointCatalog as Catalog

class ProtonNativeExporterTest {
    @Test fun s13ExplicitStrategiesOnly() {
        val plain = ProtonNativeExporter.Output("""{"type":"wireguard","peers":[{"address":"192.0.2.1","port":51820}]}""", emptyList())
        for (strategy in ProtonNativeExporter.s13Strategies) {
            val node = JSONObject(ProtonNativeExporter.diagnostic(plain, strategy).endpointJson)
            assertEquals("proton_udp_byedpi", node.getString("transport"))
            assertEquals(strategy, node.getJSONObject("byedpi").getString("strategy"))
            assertEquals(strategy == "adaptive", node.getJSONObject("byedpi").getBoolean("adaptive"))
        }
        assertFalse(JSONObject(plain.endpointJson).has("transport"))
        for (strategy in ProtonNativeExporter.s13Strategies) {
            val node = JSONObject(ProtonNativeExporter.diagnostic(plain, strategy).endpointJson)
            val hybrid = node.getJSONObject("byedpi")
            assertEquals(strategy == "adaptive", hybrid.getBoolean("adaptive"))
            assertEquals(ProtonNativeExporter.hasL1(strategy), hybrid.has("l1_domain"))
            assertEquals(ProtonNativeExporter.hasJunk(strategy), hybrid.has("jc"))
            if (hybrid.has("jc")) assertEquals(3, hybrid.getInt("jc"))
        }
        assertTrue(runCatching { ProtonNativeExporter.diagnostic(plain, "invalid") }.isFailure)
        assertTrue(runCatching { ProtonNativeExporter.diagnostic(plain, "junk_only",
            ProtonNativeExporter.HybridSettings(jc = 17)) }.isFailure)
    }
    @Test fun s13DiagnosticRejectsMissingOrMutatedPeerFields() {
        val valid = """{"type":"wireguard","peers":[{"address":"192.0.2.1","port":51820}]}"""
        for (input in listOf(
            valid.replace("\"type\":\"wireguard\"", "\"type\":\"socks\""),
            valid.replace(",\"port\":51820", ""),
            valid.replace("51820", "0"),
            valid.replace("51820", "65536"),
            valid.replace("51820", "51820.5"),
            valid.replace("51820", "51820,\"reserved\":[0,0,0]"),
            valid.replace("\"peers\"", "\"amnezia\":{},\"peers\"")
        )) {
            assertTrue(runCatching {
                ProtonNativeExporter.diagnostic(ProtonNativeExporter.Output(input, emptyList()), "baseline")
            }.isFailure)
        }
    }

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

    @Test fun s13DirectUsesConfEndpointWithOrWithoutCatalog() {
        val input = listOf(ProtonParser.Source("fixture.conf", source),
            ProtonParser.Source("ipv6.conf", source.replace("192.0.2.1:51820", "[2001:db8::1]:12345")))
        val unrelated = records.map { it.copy(online = false) }
        for (strategy in ProtonNativeExporter.s13Strategies) {
            for (catalog in listOf(emptyList(), unrelated)) {
                val batch = ProtonNativeExporter.convertS13(input, catalog, Catalog.Transport.UDP, null, strategy) {}
                assertTrue(batch.errors.isEmpty())
                assertEquals(2, batch.outputs.size)
                for ((index, output) in batch.outputs.withIndex()) {
                    val fragment = JSONObject(output.text)
                    val endpoint = fragment.getJSONArray("endpoints").getJSONObject(0)
                    val peer = endpoint.getJSONArray("peers").getJSONObject(0)
                    assertEquals(if (index == 0) "192.0.2.1" else "2001:db8::1", peer.getString("address"))
                    assertEquals(if (index == 0) 51820 else 12345, peer.getInt("port"))
                    assertEquals("proton_udp_byedpi", endpoint.getString("transport"))
                    assertEquals(strategy, endpoint.getJSONObject("byedpi").getString("strategy"))
                    assertEquals(strategy == "adaptive", endpoint.getJSONObject("byedpi").getBoolean("adaptive"))
                    assertEquals(privateKey, endpoint.getString("private_key"))
                    assertEquals(publicKey, peer.getString("public_key"))
                    assertEquals(1280, endpoint.getInt("mtu"))
                    assertEquals(17, peer.getInt("persistent_keepalive_interval"))
                    assertTrue(fragment.has("dns"))
                }
            }
            val overridden = ProtonNativeExporter.convertS13(input.take(1), emptyList(),
                Catalog.Transport.UDP, 443, strategy) {}
            assertTrue(overridden.errors.isEmpty())
            val peer = JSONObject(overridden.outputs.single().text).getJSONArray("endpoints")
                .getJSONObject(0).getJSONArray("peers").getJSONObject(0)
            assertEquals(443, peer.getInt("port"))
        }
    }

    @Test fun s13DirectRejectsInvalidEndpointOrPortWithoutCatalog() {
        for (strategy in ProtonNativeExporter.s13Strategies) {
            for (endpoint in listOf("example.com:51820", "0.0.0.0:51820", "224.0.0.1:51820",
                "256.0.0.1:51820", "[::]:51820", "[ff02::1]:51820", "192.0.2.1:0", "192.0.2.1:65536")) {
                val input = ProtonParser.Source("bad.conf", source.replace("192.0.2.1:51820", endpoint))
                val batch = ProtonNativeExporter.convertS13(listOf(input), emptyList(), Catalog.Transport.UDP, null, strategy) {}
                assertTrue(endpoint, batch.outputs.isEmpty())
                assertEquals(1, batch.errors.size)
                assertFalse(batch.errors.single().contains(privateKey))
            }
            for (port in listOf(0, 65536)) {
                val batch = ProtonNativeExporter.convertS13(listOf(ProtonParser.Source("fixture.conf", source)),
                    emptyList(), Catalog.Transport.UDP, port, strategy) {}
                assertTrue(batch.outputs.isEmpty())
                assertEquals(1, batch.errors.size)
            }
        }
        for (transport in Catalog.Transport.values()) {
            val ordinary = ProtonNativeExporter.convert(listOf(ProtonParser.Source("fixture.conf", source)), emptyList(), transport)
            assertTrue(ordinary.outputs.isEmpty())
            assertEquals(1, ordinary.errors.size)
        }
    }

    @Test fun s13ExportImportStorageAndRuntimeFence() {
        for (strategy in ProtonNativeExporter.s13Strategies) {
            val batch = ProtonNativeExporter.convertS13(listOf(ProtonParser.Source("fixture.conf", source)),
                emptyList(), Catalog.Transport.UDP, null, strategy) {}
            val fragment = JSONObject(batch.outputs.single().text)
            val original = fragment.getJSONArray("endpoints").getJSONObject(0)
            val bean = com.niefigger.hub.subscription.parse.SubscriptionJsonParser.parseJSON(fragment).single()
                as com.niefigger.hub.fmt.config.ConfigBean
            val restored = bean.clone()
            assertEquals("192.0.2.1", restored.serverAddress)
            assertEquals(51820, restored.serverPort.toInt())
            val managed = com.niefigger.hub.fmt.config.ProtonS13Profile
            val endpoint = managed.render(restored, "proxy")
            val expected = com.google.gson.JsonParser.parseString(original.put("tag", "proxy").toString()).asJsonObject
            val options = com.niefigger.hub.SingBoxOptions.MyOptions().apply {
                endpoints = mutableListOf(endpoint)
            }
            val serialized = com.niefigger.hub.fmt.serializeManagedConfig(options) { "" }
            val runtime = com.google.gson.JsonParser.parseString(serialized).asJsonObject
            assertEquals(expected, runtime.getAsJsonArray("endpoints")[0].asJsonObject)
            managed.checkRuntime(runtime, listOf(endpoint))
            for (field in listOf("transport", "byedpi", "peers")) {
                val changed = runtime.deepCopy()
                changed.getAsJsonArray("endpoints")[0].asJsonObject.remove(field)
                assertTrue(runCatching { managed.checkRuntime(changed, listOf(endpoint)) }.isFailure)
            }
            val malformed = JSONObject(original.toString()).apply { remove("transport") }
            assertTrue(runCatching {
                com.niefigger.hub.subscription.parse.SubscriptionJsonParser.parseJSON(malformed)
            }.isFailure)
        }
    }

    @Test fun baselineChangesOnlyTheExplicitTransportFields() {
        val ordinary = JSONObject(export(Catalog.Transport.UDP, ports = listOf(51820)).endpointJson)
        val batch = ProtonNativeExporter.convertS13(listOf(ProtonParser.Source("fixture.conf", source)),
            emptyList(), Catalog.Transport.UDP, null, "baseline") {}
        val endpoint = JSONObject(batch.outputs.single().text).getJSONArray("endpoints").getJSONObject(0)
        endpoint.remove("transport")
        endpoint.remove("byedpi")
        assertEquals(ordinary.keys().asSequence().toSet(), endpoint.keys().asSequence().toSet())
        for (key in ordinary.keys()) assertEquals(ordinary.get(key).toString(), endpoint.get(key).toString())
    }

    @Test fun nativeTransportsAndAddresses() {
        for ((transport, name, address, port) in listOf(
            Expected(Catalog.Transport.UDP, "", "192.0.2.1", 51820),
            Expected(Catalog.Transport.TCP, "proton_tcp", "198.51.100.1", 443),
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
