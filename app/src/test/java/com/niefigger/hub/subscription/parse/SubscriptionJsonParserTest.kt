package com.niefigger.hub.subscription.parse

import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionJsonParserTest {
    // Synthetic DER-shaped data; cryptographic parsing is exercised by NF Core.
    private fun masqueNode(h2: Boolean = false, auto: Boolean = false) = JSONObject()
        .put("type", "masque").put("tag", "WARP MASQUE").put("system", false)
        .put("address", "192.0.2.1").put("port", 443).put("use_http2", h2)
        .put("credentials", JSONObject().put("private_key", "MAMCAQE=")
            .put("public_key", "MAMCAQI=").put("ipv4", "192.0.2.2/32")
            .put("ipv6", "2001:db8::2/128"))
        .put("tls", JSONObject().put("insecure", false)).apply {
            if (auto) put("auto_http2", true).put("http2_address", "192.0.2.3").put("http2_port", 8443)
        }

    @Test fun masqueFragmentsUseExistingCustomOutboundSchema() {
        for (node in listOf(masqueNode(), masqueNode(h2 = true), masqueNode(auto = true))) {
            for (input in listOf(node, JSONObject().put("outbounds", JSONArray().put(node)), JSONArray().put(node))) {
                val bean = SubscriptionJsonParser.parseJSON(input).single() as ConfigBean
                assertEquals(1, bean.type)
                assertEquals("WARP MASQUE", bean.name)
                assertEquals("MASQUE (NF Core)", bean.displayType())
                assertEquals(node.toString(), JSONObject(bean.config).toString())
                assertEquals(bean.config, bean.clone().config)
            }
        }
    }

    private fun lxNode(mode: String) = JSONObject()
        .put("type", "masque").put("tag", "LxBox WARP")
        .put("server", "192.0.2.1").put("server_port", 443)
        .put("profile", "cloudflare").put("vhttp", mode)
        .put("private_key", "MAMCAQE=").put("public_key", "MAMCAQI=")
        .put("ip", "192.0.2.2/32").put("ipv6", "2001:db8::2/128")
        .put("tls", JSONObject().put("server_name", "example.com")).put("mtu", 1280)

    @Test fun lxBoxMasqueMapsTransportCredentialsAndExplicitSni() {
        for (mode in listOf("h2", "h3", "auto")) {
            val input = lxNode(mode)
            val before = input.toString()
            val bean = SubscriptionJsonParser.parseJSON(input).single() as ConfigBean
            val node = JSONObject(bean.config)
            assertEquals("LxBox WARP", bean.name)
            assertEquals("192.0.2.1", node.getString("address"))
            assertEquals(443, node.getInt("port"))
            assertEquals(mode == "h2", node.getBoolean("use_http2"))
            assertEquals(mode == "auto", node.optBoolean("auto_http2"))
            if (mode == "auto") {
                assertEquals("192.0.2.1", node.getString("http2_address"))
                assertEquals(443, node.getInt("http2_port"))
            }
            assertEquals("MAMCAQE=", node.getJSONObject("credentials").getString("private_key"))
            assertEquals("MAMCAQI=", node.getJSONObject("credentials").getString("public_key"))
            assertEquals("192.0.2.2/32", node.getJSONObject("credentials").getString("ipv4"))
            assertEquals("2001:db8::2/128", node.getJSONObject("credentials").getString("ipv6"))
            assertEquals("example.com", node.getJSONObject("tls").getString("server_name"))
            assertFalse(node.has("profile"))
            assertFalse(node.has("vhttp"))
            assertFalse(node.has("private_key"))
            assertEquals(before, input.toString())
        }
    }

    @Test fun masqueImportDoesNotReplaceAnExplicitSniOrPersistAnInferredName() {
        for (mode in listOf("h2", "h3", "auto")) {
            for (name in listOf("example.com", "consumer-masque.cloudflareclient.com")) {
                val input = lxNode(mode).put("tls", JSONObject().put("server_name", name))
                val bean = SubscriptionJsonParser.parseJSON(input).single() as ConfigBean
                assertEquals(name, JSONObject(bean.config).getJSONObject("tls").getString("server_name"))
            }
            val input = lxNode(mode).apply { remove("tls") }
            val bean = SubscriptionJsonParser.parseJSON(input).single() as ConfigBean
            assertFalse(JSONObject(bean.config).getJSONObject("tls").has("server_name"))
        }
        val native = masqueNode().put("tls", JSONObject().put("server_name", "consumer-masque.cloudflareclient.com"))
        val bean = SubscriptionJsonParser.parseJSON(native).single() as ConfigBean
        assertEquals("consumer-masque.cloudflareclient.com",
            JSONObject(bean.config).getJSONObject("tls").getString("server_name"))
    }

    @Test fun lxBoxMasqueRejectsUnmappedOptionsAndMixedDialects() {
        val cases = listOf(
            lxNode("h4"), lxNode("auto").put("profile", "standard"),
            lxNode("h2").put("mtu", 1400), lxNode("auto").put("address", "192.0.2.3"),
            lxNode("h3").put("tls", JSONObject().put("insecure", true)),
            lxNode("h3").put("idle_timeout", "30s"),
            lxNode("h3").put("tls", JSONObject().put("disable_sni", true))
        )
        for (node in cases) assertTrue(runCatching { SubscriptionJsonParser.parseJSON(node) }.isFailure)
    }

    @Test fun rejectMasqueEnrollmentAndUnsafeOptions() {
        val invalid = listOf(
            masqueNode().apply { remove("credentials") },
            masqueNode().put("profile", JSONObject()),
            masqueNode().put("system", true),
            masqueNode().put("tls", JSONObject().put("insecure", true)),
            masqueNode().put("port", "443"),
            masqueNode(auto = true).put("use_http2", true),
            masqueNode(auto = true).apply { remove("http2_address") },
            masqueNode().apply { getJSONObject("credentials").put("private_key", "SECRET-INVALID") }
        )
        for (node in invalid) {
            val failure = runCatching { SubscriptionJsonParser.parseJSON(node) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertFalse(failure!!.message.orEmpty().contains("SECRET-INVALID"))
        }
    }

    @Test fun managedOutboundsAndEndpointsRetainOrderAndEndpointName() {
        val json = JSONObject("""{
            "outbounds":[{"type":"direct","tag":"direct"},
                {"type":"socks","tag":"proxy","server":"example.org","server_port":1080,"remarks":"SOCKS"}],
            "endpoints":[{"type":"wireguard","tag":"WG","name":"wg0","peers":[]}],
            "route":{"final":"proxy"}
        }""")
        val result = RawUpdater.parseJSON(json, "fixture.json").map { it as ConfigBean }
        assertEquals(listOf("SOCKS", "WG"), result.map { it.name })
        assertTrue(result.all { it.type == 1 })
        val outbound = JSONObject(result[0].config)
        assertFalse(outbound.has("remarks"))
        assertEquals("example.org", outbound.getString("server"))
        assertEquals("wg0", JSONObject(result[1].config).getString("name"))
        assertTrue(json.getJSONArray("outbounds").getJSONObject(1).has("remarks"))
        assertEquals(result.map { it.config },
            SubscriptionJsonParser.parseJSON(json, "fixture.json").map { (it as ConfigBean).config })
    }

    @Test fun arrayRecursionPreservesSingleFileNameAndSkipsScalars() {
        val node = JSONObject("""{"type":"socks","tag":"proxy","server":"example.org","server_port":1080}""")
        val single = JSONArray().put(JSONArray().put(node))
        assertEquals("fixture", RawUpdater.parseJSON(single, "fixture.json").single().name)
        val multiple = JSONArray().put(node).put(123).put(JSONArray().put(node))
        val names = RawUpdater.parseJSON(multiple, "fixture.json").map { it.name }
        assertEquals(listOf("example.org:1080", "example.org:1080"), names)
        assertTrue(RawUpdater.parseJSON(JSONArray().put(false).put(JSONObject())).isEmpty())
    }

    @Test fun xrayDispatchAndLegacyTrojanGoRemainTyped() {
        val xray = JSONObject("""{"protocol":"vless","settings":{
            "address":"example.org","port":443,"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}}""")
        val vless = RawUpdater.parseJSON(xray).single() as VMessBean
        assertTrue(vless.isVLESS)
        assertEquals("example.org", vless.serverAddress)
        xray.getJSONObject("settings").put("password", "invalid-cross-protocol-field")
        assertTrue(runCatching { RawUpdater.parseJSON(xray) }.isFailure)
        val legacy = RawUpdater.parseJSON(JSONObject("""{"remote_addr":"example.org","password":"fixture","remarks":"TG"}"""))
            .single() as TrojanGoBean
        assertEquals("fixture", legacy.password)
        assertEquals("TG", legacy.name)
    }
}
