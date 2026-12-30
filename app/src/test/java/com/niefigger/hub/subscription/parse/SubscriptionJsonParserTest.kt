package com.niefigger.hub.subscription.parse

import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.config.wireguard.proton.ProtonHandshake
import com.niefigger.hub.config.wireguard.proton.ProtonMasqueChain
import com.niefigger.hub.fmt.config.ProtonWarpProfile
import com.niefigger.hub.fmt.HandshakeRuntime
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

    @Test fun retiredS14JsonCannotFallThroughToCustomOutbound() {
        val node = JSONObject().put("type", "wireguard").put("tag", "fixture")
            .put("transport", "proton_tcp_byedpi").put("peers", JSONArray())
        for (input in listOf(node, JSONObject().put("endpoints", JSONArray().put(node)), JSONArray().put(node))) {
            val failure = runCatching { SubscriptionJsonParser.parseJSON(input) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertTrue(failure!!.message.orEmpty().contains("Experimental S14 transport is retired"))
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

    private fun generatedWg(tag: String) = JSONObject()
        .put("type", "wireguard").put("tag", tag)
        .put("address", JSONArray().put("10.2.0.2/32"))
        .put("private_key", "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=")
        .put("mtu", 1280)
        .put("peers", JSONArray().put(JSONObject().put("address", "192.0.2.1").put("port", 51820)
            .put("public_key", "CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg=")
            .put("allowed_ips", JSONArray().put("0.0.0.0/0").put("::/0")).put("persistent_keepalive_interval", 0)))

    private fun generatedChain(awg: Boolean): JSONObject {
        val inner = generatedWg("proxy").put("detour", "warp-outer")
        val root = JSONObject().put("route", JSONObject().put("final", "proxy"))
        if (awg) root.put("endpoints", JSONArray().put(generatedWg("warp-outer")
            .put("amnezia", JSONObject().put("jc", 3))).put(inner))
        else root.put("outbounds", JSONArray().put(masqueNode(h2 = true).put("tag", "warp-outer")))
            .put("endpoints", JSONArray().put(inner))
        return root.put("dns", JSONObject().put("servers", JSONArray().put(JSONObject()
            .put("type","udp").put("tag","proton-dns-1").put("server","10.2.0.1")
            .put("server_port",53).put("detour","proxy"))).put("final","proton-dns-1"))
    }

    @Test fun hd3FixedTransportsRoundTripWithoutPermanentDetourOrFallback() {
        for (h2 in listOf(true, false)) {
            val pair = generatedChain(false)
            val helper = pair.getJSONArray("outbounds").getJSONObject(0)
            helper.put("use_http2", h2).getJSONObject("tls").put("server_name", "helper.invalid")
            val hd = ProtonHandshake.prepare(ProtonMasqueChain.Prepared("{}", pair.toString()))
            val root = JSONObject(hd.chainJson)
            val bean = RawUpdater.parseJSON(root, "hd.json").single() as ConfigBean
            val copy = bean.clone()
            assertEquals("Proton Handshake Detour", copy.displayType())
            val admission = com.niefigger.hub.fmt.internal.AutoSelectAdmission
            admission.checkStored(copy, com.niefigger.hub.database.ProxyGroup())
            assertTrue(runCatching { admission.checkProfile(copy) }.isFailure)
            assertEquals(root.toString(), JSONObject(ProtonWarpProfile.export(copy)).toString())
            assertTrue(runCatching { ProtonWarpProfile.render(copy, "x", "y") }.isFailure)
            val runtime = JSONObject(HandshakeRuntime.compose(copy, """{"dns":{"final":"system"},"outbounds":[{"type":"direct"}]}"""))
            val rule = runtime.getJSONObject("route").getJSONArray("rules").getJSONObject(0)
            assertEquals("hijack-dns", rule.getString("action"))
            assertEquals(53, rule.getJSONArray("port").getInt(0))
            assertEquals("proxy", runtime.getJSONObject("route").getString("final"))
            assertEquals("proxy", runtime.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("detour"))
            val wg = runtime.getJSONArray("endpoints").getJSONObject(0)
            assertFalse(wg.has("detour"))
            assertEquals("10.2.0.1", wg.getJSONObject(ProtonHandshake.KEY).getString("probe_dns"))
            assertEquals(1, runtime.getJSONArray("outbounds").length())
            assertEquals(h2, runtime.getJSONArray("outbounds").getJSONObject(0).getBoolean("use_http2"))
            assertTrue(runCatching { HandshakeRuntime.rejectRaw(runtime.toString()) }.isFailure)
            fun rejected(change: (JSONObject, JSONObject, JSONObject) -> Unit) {
                val bad = JSONObject(hd.chainJson)
                change(bad, bad.getJSONArray("endpoints").getJSONObject(0), bad.getJSONArray("outbounds").getJSONObject(0))
                assertFalse(ProtonWarpProfile.validate(bad))
                assertTrue(ProtonWarpProfile.recognizes(bad))
            }
            rejected { _, w, _ -> w.put("detour", "warp-outer") }
            rejected { _, w, _ -> w.getJSONObject(ProtonHandshake.KEY).put("on_failure", "direct") }
            rejected { _, w, _ -> w.getJSONObject(ProtonHandshake.KEY).put("probe_dns", "10.2.0.2") }
            rejected { _, w, _ -> w.getJSONArray("peers").getJSONObject(0).put("allowed_ips", JSONArray().put("10.0.0.0/8")) }
            rejected { _, _, m -> m.put("auto_http2", true) }
            rejected { _, _, m -> m.getJSONObject("tls").put("insecure", true) }
            rejected { r, _, _ -> r.getJSONObject("route").put("final", "warp-outer") }
            rejected { r, _, _ -> r.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).put("detour","direct") }
        }
    }

    @Test fun hd3RequiresVerifiedVpnAndUnambiguousRouting() {
        HandshakeRuntime.admit(true,true,false,false,false,"[]")
        for (i in 0..5) assertTrue(runCatching {
            HandshakeRuntime.admit(i != 0, i != 1, i == 2, i == 3, i == 4, if (i == 5) "[{}]" else "[]")
        }.isFailure)
    }

    @Test fun generatedProtonChainsAreOneManagedProfileAndRetainBothNodes() {
        for (awg in listOf(false, true)) {
            val source = generatedChain(awg)
            val bean = RawUpdater.parseJSON(source, "proton-verified.json").single() as ConfigBean
            assertEquals(1, bean.type)
            assertEquals("proton-verified", bean.name)
            assertEquals(if (awg) "Proton over AmneziaWG" else "Proton over MASQUE", bean.displayType())
            assertEquals(source.toString(), JSONObject(bean.clone().config).toString())
            val rendered = com.niefigger.hub.fmt.config.ProtonWarpProfile.render(bean, "exit", "outer")
            assertEquals("outer", JSONObject(rendered.outer.config).getString("tag"))
            assertEquals("exit", JSONObject(rendered.inner.config).getString("tag"))
            assertEquals("outer", JSONObject(rendered.inner.config).getString("detour"))
            assertEquals(awg, rendered.outerEndpoint)
        }
    }

    @Test fun generatedNativeAwgChainPreservesDeclarativeOptions() {
        val source = generatedChain(true)
        val outer = source.getJSONArray("endpoints").getJSONObject(0)
        val options = outer.getJSONObject("amnezia").put("ip", "quic").put("id", "example.com").put("ib", "firefox")
        val bean = RawUpdater.parseJSON(source, "native-awg.json").single() as ConfigBean
        val copy = bean.clone()
        val rendered = com.niefigger.hub.fmt.config.ProtonWarpProfile.render(copy, "exit", "outer")
        assertEquals(options.toString(), JSONObject(rendered.outer.config).getJSONObject("amnezia").toString())
        assertFalse(JSONObject(rendered.inner.config).has("amnezia"))
        val exported = JSONObject(com.niefigger.hub.fmt.config.ProtonWarpProfile.export(copy))
        assertEquals(source.toString(), exported.toString())
        for (invalid in listOf(
            JSONObject(options.toString()).put("i1","<r 64>"),
            JSONObject(options.toString()).put("ib","curl"),
            JSONObject(options.toString()).put("id","bad domain"),
            JSONObject(options.toString()).put("ip","dns"),
            JSONObject(options.toString()).put("ip",true),
            JSONObject(options.toString()).apply { remove("ip") }
        )) {
            outer.put("amnezia",invalid)
            assertFalse(com.niefigger.hub.fmt.config.ProtonWarpProfile.validate(source))
        }
    }

    @Test fun brokenGeneratedChainIsRejectedInsteadOfFlattened() {
        val source = generatedChain(false)
        source.getJSONArray("endpoints").getJSONObject(0).put("detour", "direct")
        assertTrue(runCatching { RawUpdater.parseJSON(source) }.isFailure)
        val extra = generatedChain(false)
        extra.getJSONArray("outbounds").put(JSONObject().put("type","direct").put("tag","direct"))
        assertTrue(runCatching { RawUpdater.parseJSON(extra) }.isFailure)
    }


    @Test fun generatedProtonProfileJsonAndSnLinkRoundTrip() {
        for (awg in listOf(false, true)) {
            val source = generatedChain(awg)
            val bean = RawUpdater.parseJSON(source, "proton.json").single() as ConfigBean
            val entity = com.niefigger.hub.database.ProxyEntity().putBean(bean)
            val (json, name) = entity.exportConfig()
            assertEquals("proton.json", name)
            val restored = RawUpdater.parseJSON(JSONObject(json), name).single() as ConfigBean
            assertEquals(source.toString(), JSONObject(restored.config).toString())
            val link = entity.toStdLink(compact = true)
            val shared = com.niefigger.hub.fmt.parseUniversal(link) as ConfigBean
            assertEquals(bean.name, shared.name)
            assertEquals(bean.config, shared.config)
            assertEquals(bean.type, shared.type)
        }
    }

    @Test fun incompleteOrRetargetedProtonGraphCannotFallBackToSeparateProfiles() {
        val broken = generatedChain(false)
        broken.getJSONObject("route").put("final", "direct")
        assertTrue(runCatching { RawUpdater.parseJSON(broken) }.isFailure)
        val missing = generatedChain(false).apply { remove("outbounds") }
        assertTrue(runCatching { RawUpdater.parseJSON(missing) }.isFailure)
    }

}
