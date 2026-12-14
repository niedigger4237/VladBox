package com.niefigger.hub.fmt

import com.google.gson.JsonParser
import com.niefigger.hub.Key
import com.niefigger.hub.SingBoxOptions.*
import com.niefigger.hub.bg.root.RootDaemon
import com.niefigger.hub.bg.root.RootNativeDnsCachePolicy
import com.niefigger.hub.bg.root.RootServiceControlCyclePolicy
import com.niefigger.hub.config.dns.BootstrapDnsPolicy
import com.niefigger.hub.config.dns.DnsRoutingPolicy
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinition
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinitionTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AutoSelectRuntimeTest {
    private fun fixture(strategy: String, local: Boolean) = XrayAutoSelectDefinitionTest().fixture().apply {
        val group = getJSONObject("routing").getJSONArray("balancers").getJSONObject(0)
        if (strategy != "leastLoad") {
            group.put("strategy", JSONObject().put("type", strategy))
            remove("burstObservatory")
            if (strategy == "leastPing") {
                put("observatory", JSONObject("""{"subjectSelector":["proxy"],"enableConcurrency":true,
                    "probeURL":"https://probe.invalid/204","probeInterval":"1m"}"""))
            }
        } else {
            group.getJSONObject("strategy").getJSONObject("settings").put("costs",
                JSONArray("""[{"match":"^proxy-2$","regexp":true,"value":2.5}]"""))
            getJSONObject("burstObservatory").getJSONObject("pingConfig")
                .put("destination", "https://probe.invalid/204").put("httpMethod", "GET")
                .put("connectivity", "https://control.invalid/204").put("connectivityOutbound", "proxy-2")
        }
        if (local) for (i in 0 until 14) getJSONArray("outbounds").getJSONObject(i)
            .getJSONObject("settings").put("address", "127.0.0.1").put("port", 1)
    }

    @Test fun allIngressNamesAndOnlyTheLogicalProfileAreDependencies() {
        val bean = XrayAutoSelectDefinition.prepare(fixture("leastLoad", false)).single()
        val reserved = mutableListOf("nf-member-42-1")
        val group = AutoSelectRuntime.generate(bean, 42, "auto", reserved, false, false, "")
        val domains = mutableListOf<String>()
        BootstrapDnsPolicy.appendIngressDomains(domains, group.ingress.toSet(),
            DnsRoutingPolicy.Servers(DnsServerAddress.parse("1.1.1.1"), null))
        assertEquals((1..14).map { "full:node$it.example.org" }.toSet(), domains.toSet())
        assertEquals(15, reserved.distinct().size)
        assertNotEquals("nf-member-42-1", group.outbounds[1]._hack_config_map["tag"])
        assertNotEquals("nf-member-42-2", SelectorRoutingPolicy.allocateName("nf-member-42-2", reserved, emptySet()))
        assertTrue(SelectorRoutingPolicy.subscriptionAffected(true, 42, -1, setOf(42L), emptySet(), emptySet(), setOf(42L)))
        assertTrue(SelectorRoutingPolicy.subscriptionAffected(true, 1, 8, setOf(42L), setOf(42L), setOf(8L), setOf(42L)))
        assertFalse(SelectorRoutingPolicy.subscriptionAffected(true, 42, -1, setOf(42L), emptySet(), emptySet(), setOf(43L)))
    }

    private fun nativeDefinition(strategy: String, weights: String, source: JSONObject = fixture("random", true)) =
        XrayAutoSelectDefinition.prepare(source).single().apply {
            definition = JSONObject(definition).put("version", 2)
                .put("strategy", JSONObject().put("type", strategy))
                .put("weights", JSONArray(weights)).toString()
        }

    @Test fun rejectAmbiguousOrInvalidWeights() {
        for (value in listOf("0", "-1", "1.5", "1000001", "2147483648", "\"1\"")) {
            val invalid = nativeDefinition("weightedRandom", """[{"tag":"proxy","weight":$value}]""")
            assertThrows(IllegalArgumentException::class.java) { invalid.clone() }
        }
        for (rows in listOf("[]", """[{"tag":"absent","weight":1}]""",
            """[{"tag":"proxy","weight":1},{"tag":"proxy","weight":2}]""")) {
            val invalid = nativeDefinition("weightedRoundRobin", rows)
            assertThrows(IllegalArgumentException::class.java) { invalid.clone() }
        }
        for (name in listOf("weightedRoundRobin", "weightedRandom", "random", "roundRobin")) {
            val source = fixture(name, true)
            source.getJSONObject("routing").getJSONArray("balancers").getJSONObject(0)
                .getJSONObject("strategy").put("settings", JSONObject("""{"weights":[{"tag":"proxy","weight":5}]}"""))
            assertThrows(Exception::class.java) { XrayAutoSelectDefinition.prepare(source) }
        }
    }

    private fun xhttp(input: JSONObject) {
        val nodes = input.getJSONArray("outbounds")
        nodes.getJSONObject(10).getJSONObject("streamSettings")
            .put("network", "splithttp").put("splithttpSettings",
                JSONObject("""{"mode":"auto","host":"front.invalid","path":"/pipe"}"""))
        nodes.getJSONObject(12).put("streamSettings", JSONObject("""{"network":"xhttp","security":"tls",
            "tlsSettings":{"serverName":"edge.invalid","alpn":["h2"]},
            "xhttpSettings":{"mode":"stream-one","path":"/pipe","extra":{}}}"""))
    }

    @Test fun xhttpAdmission() {
        val input = fixture("random", false).also(::xhttp)
        val settings = input.getJSONArray("outbounds").getJSONObject(12)
            .getJSONObject("streamSettings").getJSONObject("xhttpSettings")
        val other = fixture("roundRobin", false).also(::xhttp)
        val pair = JSONArray().put(input).put(other)
        assertEquals(2, XrayAutoSelectDefinition.parseExplicit(pair).size)
        val first = XrayAutoSelectDefinition.prepare(input).single().clone()
        assertEquals(first.definition, first.clone().definition)
        for (field in listOf("downloadSettings", "unknown", "headers", "xmux", "uplinkDataKey")) {
            settings.put("extra", JSONObject().put(field, "sensitive"))
            val e = assertThrows(IllegalArgumentException::class.java) { XrayAutoSelectDefinition.prepare(input) }
            assertFalse(e.message.orEmpty().contains("sensitive"))
            assertThrows(IllegalArgumentException::class.java) { XrayAutoSelectDefinition.parseExplicit(pair) }
        }
        settings.remove("extra")
        for (mode in listOf("unknown", "packet-up", "stream-up", "auto")) {
            settings.put("mode", mode)
            assertThrows(IllegalArgumentException::class.java) { XrayAutoSelectDefinition.prepare(input) }
        }
    }

    @Test fun rejectInsecureOrAlternateTransport() {
        for (bad in listOf("allowInsecure", "h3", "downloadSettings", "path", "shortId")) {
            val input = fixture("random", false).also(::xhttp)
            val nodes = input.getJSONArray("outbounds")
            val stream = nodes.getJSONObject(12).getJSONObject("streamSettings")
            when (bad) {
                "allowInsecure" -> stream.getJSONObject("tlsSettings").put(bad, true)
                "h3" -> stream.getJSONObject("tlsSettings").put("alpn", JSONArray().put(bad))
                "shortId" -> nodes.getJSONObject(10).getJSONObject("streamSettings")
                    .getJSONObject("realitySettings").put(bad, "xyz")
                "path" -> stream.getJSONObject("xhttpSettings").put(bad, "//alternate.invalid")
                else -> stream.getJSONObject("xhttpSettings").getJSONObject("extra")
                    .put(bad, JSONObject().put("address", "127.0.0.1"))
            }
            assertThrows(IllegalArgumentException::class.java) { XrayAutoSelectDefinition.prepare(input) }
        }
    }

    @Test fun kotlinToNativeContract() = contract(false)
    @Test fun xhttpToNativeContract() = contract(true)
    private fun contract(withXhttp: Boolean) {
        val prefix = if (withXhttp) "xhttp-" else ""
        val modes = listOf(Key.MODE_VPN, Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY,
            Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS)
        val directory = System.getenv("NF_AUTO_SELECT_FIXTURES")?.let { File(it).apply { mkdirs() } }
        for (strategy in listOf("leastLoad", "leastPing", "roundRobin", "random", "weightedRoundRobin", "weightedRandom")) {

            for ((index, mode) in modes.withIndex()) {
                val weighted = strategy.startsWith("weighted")
                val input = fixture(if (weighted) "random" else strategy, true)
                if (index == 0 && strategy == "leastLoad") {
                    val original = XrayAutoSelectDefinitionTest().fixture()
                    input.put("routing", original.getJSONObject("routing"))
                    input.put("burstObservatory", original.getJSONObject("burstObservatory"))
                }
                if (withXhttp) xhttp(input)
                val bean = if (weighted) nativeDefinition(strategy,
                    """[{"tag":"proxy-2","weight":2},{"tag":"proxy","weight":5}]""", input).clone()
                else XrayAutoSelectDefinition.prepare(input).single()
                val selector = index % 2 == 1
                val export = index == 4
                val groupTag = if (selector) "auto" else TAG_PROXY
                val group = AutoSelectRuntime.generate(bean, 42, groupTag, mutableListOf(), false, export, "prefer_ipv4")
                val plan = ManagedInboundPolicy.plan(mode, false, 1081, 1082, 1083)
                val options = MyOptions().apply {
                    inbounds = managedInbounds(plan, LOCALHOST, { include_interface = listOf("lo") }) {
                        address = listOf("172.19.0.1/28")
                        stack = "mixed"
                        mtu = 1500
                    }
                    outbounds = group.outbounds.toMutableList()
                    if (selector) outbounds.add(0, Outbound_SelectorOptions().apply {
                        type = "selector"
                        tag = TAG_PROXY
                        default_ = groupTag
                        outbounds = listOf(groupTag, "ordinary")
                    })
                    if (selector) outbounds.add(Outbound_SocksOptions().apply {
                        type = "socks"
                        tag = "ordinary"
                        server = LOCALHOST
                        server_port = 1
                    })
                    dns = DNSOptions().apply {
                        servers = listOf(DNSServerOptions().apply { tag = "dns-direct"; type = "local" })
                        final_ = "dns-direct"
                    }
                    route = RouteOptions().apply {
                        default_domain_resolver = "dns-direct"
                        final_ = TAG_PROXY
                        rules = listOf(Rule_DefaultOptions().apply {
                            domain_suffix = listOf("user.invalid")
                            outbound = TAG_PROXY
                        })
                    }
                }
                val raw = serializeManagedConfig(options) { "" }
                val json = if (export) ProfileJsonNames.export(raw, mapOf(TAG_PROXY to "Exported auto")) else raw
                val root = JsonParser.parseString(json).asJsonObject
                ManagedConfigReferences.check(root)
                ManagedInboundPolicy.validate(root, plan, RootDaemon.TUN_DEVICE)
                ModernDnsValidation.check(root)
                assertFalse(json.contains("provider-inbound") || json.contains("dns-query") || json.contains("fallback"))
                assertTrue(json.contains("user.invalid"))
                assertEquals("dns-direct", root.getAsJsonObject("dns")["final"].asString)
                val nodes = root.getAsJsonArray("outbounds").map { it.asJsonObject }
                val auto = nodes.single { it["type"].asString == "auto_select" }
                val members = auto.getAsJsonArray("members").map { it.asJsonObject }
                assertEquals(14, members.size)
                assertEquals(14, members.map { it["outbound"].asString }.distinct().size)
                assertFalse(nodes.any { it["type"].asString == "direct" })
                for ((i, member) in members.withIndex()) {
                    assertEquals(if (i == 0) "proxy" else "proxy-${i + 1}", member["tag"].asString)
                    val proxy = nodes.single { it["tag"] == member["outbound"] }
                    assertEquals("vless", proxy["type"].asString)
                    if (withXhttp && i in listOf(10, 12)) {
                        val tr = proxy.getAsJsonObject("transport")
                        assertEquals("xhttp", tr["type"].asString)
                        assertEquals("stream-one", tr["mode"].asString)
                        assertEquals("/pipe", tr["path"].asString)
                        assertFalse(tr.has("download"))
                        val tls = proxy.getAsJsonObject("tls")
                        assertFalse(tls["insecure"].asBoolean)
                        assertEquals(i == 10, tls.has("reality"))
                        continue
                    }
                    assertEquals(i % 2 == 1 && i < 10, proxy.has("transport"))
                    if (proxy.has("transport")) assertEquals(if (i == 9) "127.0.0.1:1" else "example.net",
                        proxy.getAsJsonObject("transport")["authority"].asString)
                    val tls = proxy.getAsJsonObject("tls")
                    assertFalse(tls["insecure"].asBoolean)
                    assertTrue(tls.getAsJsonObject("reality")["enabled"].asBoolean)
                }
                assertEquals(strategy, auto["strategy"].asString)
                assertEquals(weighted, auto.has("weights"))
                if (weighted) {
                    val rows = auto.getAsJsonArray("weights")
                    assertEquals(members.map { it["tag"] }, rows.map { it.asJsonObject["tag"] })
                    assertEquals(listOf(5, 2) + List(12) { 1 }, rows.map { it.asJsonObject["weight"].asInt })
                }
                when (strategy) {
                    "leastLoad" -> {
                        val load = auto.getAsJsonObject("least_load")
                        assertEquals("3s", load["max_rtt"].asString)
                        if (index != 0) assertEquals(2.5, load.getAsJsonArray("costs")[0].asJsonObject["value"].asDouble, 0.0)
                        val observer = auto.getAsJsonObject("observer")
                        assertEquals("8h", observer["interval"].asString)
                        if (index != 0) assertEquals("GET", observer["http_method"].asString)
                        if (index == 0) assertFalse(observer.has("connectivity_outbound"))
                        else assertEquals(members[1]["outbound"], observer["connectivity_outbound"])
                    }
                    "leastPing" -> {
                        val observer = auto.getAsJsonObject("observer")
                        assertTrue(observer["enable_concurrency"].asBoolean)
                        assertEquals("https://probe.invalid/204", observer["destination"].asString)
                        assertEquals("1m", observer["interval"].asString)
                    }
                    else -> assertFalse(auto.has("observer"))
                }
                assertFalse(RootServiceControlCyclePolicy.requiresFullCycle(true, true, json))
                assertNull(RootNativeDnsCachePolicy.scope(json, "tun", "a".repeat(64), "1", true, true, true, selector, false))
                directory?.resolve("$prefix$strategy-$index.json")?.writeText(json)
            }
        }
    }
}
