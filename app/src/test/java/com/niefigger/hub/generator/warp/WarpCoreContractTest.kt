package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
import com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity
import com.niefigger.hub.fmt.wireguard.WireGuardConf
import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean
import java.io.File
import java.util.Base64
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import com.niefigger.hub.config.wireguard.proton.ProtonHandshake
import com.niefigger.hub.config.wireguard.proton.ProtonMasqueChain
import com.niefigger.hub.config.wireguard.proton.ProtonNativeExporter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic accounts only. CI feeds the actual ephemeral graphs to the pinned core. */
class WarpCoreContractTest {
    private fun asset(name: String) = requireNotNull(javaClass.classLoader?.getResourceAsStream(name))
        .bufferedReader().use { it.readText() }

    private fun emit(name: String, raw: String) {
        System.getenv("NF_WARP_FIXTURES")?.let { path ->
            val dir = File(path)
            check(dir.mkdirs() || dir.isDirectory)
            File(dir, "$name.json").writeText(raw)
        }
    }

    private val keys = List(2) { n ->
        Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1 + n).toByte() })
    }

    @Test fun everyAdaptiveProfileReachesTheProbeAndManualSipRetainsBothPackets() = runBlocking {
        val generator = WarpGenerator(::asset)
        val seed = generator.presets.newSeed(Random(155))
        val account = WarpAccount(keys[0], keys[1], "192.0.2.2", "2001:db8::2")
        var attempts = 0
        var sip = 0
        fun inspect(raw: String): JSONObject {
            val root = JSONObject(raw)
            val endpoint = root.getJSONArray("endpoints").getJSONObject(0)
            assertEquals("proxy", root.getJSONObject("route").getString("final"))
            assertEquals("proxy", endpoint.getString("tag"))
            assertEquals(2, endpoint.getJSONArray("address").length())
            assertEquals(keys[0], endpoint.getString("private_key"))
            val peer = endpoint.getJSONArray("peers").getJSONObject(0)
            assertEquals(keys[1], peer.getString("public_key"))
            assertTrue(peer.getInt("port") in 1..65535)
            assertTrue(peer.getString("address").isNotBlank())
            assertFalse(peer.has("reserved"))
            val awg = endpoint.getJSONObject("amnezia")
            assertFalse(awg.has("l1"))
            assertTrue(awg.has("ip") || awg.has("i1"))
            return awg
        }
        WarpAdaptivePreparation.select(generator, account, seed, WarpGenerator.Settings(),
            ProtonAwgSelection.Mode.LOWEST_LATENCY, probe = { raw ->
                val awg = inspect(raw)
                if (awg.optString("i1").startsWith("<b 0x494e56495445", true)) {
                    sip++
                    assertTrue(awg.getString("i2").startsWith("<b 0x"))
                }
                emit("adaptive-${++attempts}", raw)
                20
            })
        assertEquals(16, attempts)
        assertEquals(3, sip)
        val output = generator.render(account, seed, WarpGenerator.Settings(
            endpointMode = WarpPresets.EndpointMode.CUSTOM, customEndpoint = "162.159.192.1:2408",
            variant = WarpConfExporter.Variant.SIP))
        val manual = ProtonNativeConnectivity.standaloneWarpConfig(output)
        assertTrue(inspect(manual).has("i2"))
        emit("manual-sip", manual)
    }

    @Test fun plainWireGuardAndClassicAwg() {
        for (classic in listOf(false, true)) {
            val ini = """
                [Interface]
                Address = 192.0.2.2/32, 2001:db8::2/128
                PrivateKey = ${keys[0]}
                ${if (classic) "Jc = 4\nJmin = 40\nJmax = 70" else "Reserved = 1,2,3"}
                [Peer]
                PublicKey = ${keys[1]}
                AllowedIPs = 0.0.0.0/0, ::/0
                Endpoint = 162.159.192.1:2408
            """.trimIndent()
            val endpoint = JSONObject(buildSingBoxEndpointWireguardBean(WireGuardConf.parse(ini)).asMap())
                .put("tag", "proxy")
            assertEquals(classic, endpoint.has("amnezia"))
            if (classic) {
                assertFalse(endpoint.getJSONObject("amnezia").has("i1"))
            } else {
                val peer = endpoint.getJSONArray("peers").getJSONObject(0)
                assertEquals("[1,2,3]", peer.getJSONArray("reserved").toString())
            }
            emit(if (classic) "awg1" else "plain", JSONObject().put("endpoints", JSONArray().put(endpoint))
                .put("route", JSONObject().put("final", "proxy")).toString())
        }
    }

    @Test fun forcedHttpAndAutoUseOneAccountAndDistinctCompatiblePeers() {
        val account = MasqueAccount.validated(MasqueKeys.generate().privateKeyDer, MasqueKeys.generate().publicKeyDer,
            "172.16.0.2", "2001:db8::2", "162.159.198.1", 443, "device-id", "secret-token")
        val pool = MasquePool(asset("generator/masque_endpoints.json"))
        val options = MasqueOptions(mode = MasqueMode.ADAPTIVE, onlySelectedHttp = true)
        for (http in MasqueExporter.Http.entries) {
            val all = pool.candidates(account, MasqueExporter.Settings(http = http), options)
            if (http != MasqueExporter.Http.AUTO) assertTrue(all.all { it.choice.http == http })
            val count = if (http == MasqueExporter.Http.H2) 6 else 1
            assertTrue(all.size >= count)
            all.take(count).forEachIndexed { index, c ->
                val raw = MasqueSelection().probeConfig(MasqueExporter.render(account, c.choice.settings()).text)
                val node = JSONObject(raw).getJSONArray("outbounds").getJSONObject(0)
                assertEquals(account.serverPublicKeyDer, node.getJSONObject("credentials").getString("public_key"))
                assertEquals(http == MasqueExporter.Http.H2, node.getBoolean("use_http2"))
                assertEquals(http == MasqueExporter.Http.AUTO, node.optBoolean("auto_http2"))
                if (http == MasqueExporter.Http.H2) assertFalse(node.getString("address").endsWith(".1"))
                if (http == MasqueExporter.Http.AUTO) {
                    assertEquals(account.server, node.getString("address"))
                    assertEquals("162.159.198.2", node.getString("http2_address"))
                }
                emit("masque-$http-$index", raw)
                if (index == 0 && http != MasqueExporter.Http.AUTO) {
                    val wg = JSONObject().put("tag","proxy").put("type","wireguard")
                        .put("address",JSONArray().put("10.2.0.2/32")).put("private_key",keys[0])
                        .put("peers",JSONArray().put(JSONObject().put("address","192.0.2.70")
                            .put("port",51820).put("public_key",keys[1])
                            .put("allowed_ips",JSONArray().put("0.0.0.0/0"))))
                    val source = ProtonNativeExporter.Output(wg.toString(), listOf("10.2.0.1"))
                    ProtonHandshake.checkSource(source)
                    val pair = ProtonMasqueChain.compose(source, node.toString())
                    val hd = JSONObject(ProtonHandshake.prepare(pair).chainJson)
                    hd.getJSONObject("route").put("auto_detect_interface",true)
                        .put("rules", JSONArray().put(JSONObject().put("port", JSONArray().put(53)).put("action", "hijack-dns")))
                    emit("hd3-$http", hd.toString())
                }
            }
        }
    }
}
