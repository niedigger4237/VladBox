package io.nekohasekai.sagernet.fmt.v2ray

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayChainImportTest {
    private fun node(tag: String, next: String = "") = JSONObject().apply {
        put("tag", tag)
        put("protocol", "vless")
        put("settings", JSONObject().put("address", "$tag.example.org").put("port", 443).put("id", "00000000-0000-4000-8000-000000000001").put("encryption", "none"))
        if (next.isNotEmpty()) put("streamSettings", JSONObject().put("sockopt", JSONObject().put("dialerProxy", next)))
    }
    private fun config(vararg nodes: JSONObject) = JSONObject().put("outbounds", org.json.JSONArray(nodes.toList()))

    @Test fun chainOrderAndIdentity() {
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        val beans = XrayJsonImport.parse(config(node("exit", "middle"), node("entry"), node("middle", "entry")), onChains = { chains.addAll(it) })
        val chain = chains.single { it.name == "exit (Chain)" }
        assertEquals(listOf("entry.example.org", "middle.example.org", "exit.example.org"), chain.hops.map { it.serverAddress })
        assertSame(beans[0], chain.hops.last())
        assertEquals(2, chains.size)
    }

    @Test fun rejectsMissingAndCircularReferences() {
        for (value in listOf(config(node("a", "missing")), config(node("a", "b"), node("b", "a")), config(node("a"), node("a")))) {
            assertTrue(runCatching { XrayJsonImport.parse(value, onChains = {}) }.isFailure)
        }
    }

    @Test fun legacyTransportLayerOnly() {
        val exit = node("exit").put("proxySettings", JSONObject().put("tag", "entry").put("transportLayer", true))
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        XrayJsonImport.parse(config(exit, node("entry")), onChains = { chains.addAll(it) })
        assertEquals("entry.example.org", chains.single().hops.first().serverAddress)
        exit.getJSONObject("proxySettings").put("transportLayer", false)
        assertTrue(runCatching { XrayJsonImport.parse(config(exit, node("entry")), onChains = {}) }.isFailure)
    }

    private fun additional(tag: String, protocol: String, next: String = ""): JSONObject {
        val settings = JSONObject().put("address", "$tag.example.org").put("port", 443)
        val stream = JSONObject()
        when (protocol) {
            "shadowsocks" -> settings.put("method", "aes-256-gcm").put("password", "fixture")
            "http", "socks" -> settings.put("user", "u").put("pass", "p")
            "wireguard" -> {
                val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
                settings.remove("port")
                settings.put("address", org.json.JSONArray().put("10.0.0.2/32"))
                    .put("secretKey", key)
                    .put("peers", org.json.JSONArray().put(JSONObject().put("publicKey", key)
                        .put("endpoint", "$tag.example.org:51820")))
            }
            "hysteria" -> {
                settings.put("version", 2)
                stream.put("network", "hysteria").put("security", "tls")
                    .put("hysteriaSettings", JSONObject().put("version", 2).put("auth", "fixture"))
            }
        }
        if (next.isNotEmpty()) stream.put("sockopt", JSONObject().put("dialerProxy", next))
        return JSONObject().put("tag", tag).put("protocol", protocol).put("settings", settings).put("streamSettings", stream)
    }

    @Test fun importsNativeMixedChainsInPhysicalOrder() {
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        val beans = XrayJsonImport.parse(config(
            additional("exit", "http", "middle"),
            additional("middle", "shadowsocks", "entry"),
            additional("entry", "wireguard")
        ), onChains = { chains.addAll(it) })
        val chain = chains.single { it.name == "exit (Chain)" }
        assertEquals(listOf("entry.example.org", "middle.example.org", "exit.example.org"), chain.hops.map { it.serverAddress })
        assertTrue(chain.hops[0] is io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean)
        assertTrue(chain.hops[1] is io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean)
        assertTrue(chain.hops[2] is io.nekohasekai.sagernet.fmt.http.HttpBean)
        assertSame(beans[0], chain.hops.last())
        assertEquals(2, chains.size)
    }

    @Test fun importsUdpNativeHopsAndLegacySocksDependency() {
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        val exit = additional("exit", "socks").put("proxySettings",
            JSONObject().put("tag", "middle").put("transportLayer", true))
        XrayJsonImport.parse(config(exit, additional("middle", "hysteria", "entry"),
            additional("entry", "wireguard")), onChains = { chains.addAll(it) })
        val chain = chains.single { it.name == "exit (Chain)" }
        assertEquals(listOf("entry.example.org", "middle.example.org", "exit.example.org"), chain.hops.map { it.serverAddress })
        assertTrue(chain.hops[1] is io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean)
        assertTrue(chain.hops.last() is io.nekohasekai.sagernet.fmt.socks.SOCKSBean)
    }

    @Test fun rejectsKnownIncompatibleMixedChainsBeforeCallback() {
        for (protocol in listOf("wireguard", "hysteria")) {
            var called = false
            val result = runCatching {
                XrayJsonImport.parse(config(additional("entry", "http"),
                    additional("exit", protocol, "entry")), onChains = { called = true })
            }
            assertTrue(protocol, result.isFailure)
            assertTrue(result.exceptionOrNull()?.message?.contains("requires UDP") == true)
            assertFalse(called)
        }
    }

    @Test fun rejectsMalformedChainReferences() {
        val numeric = node("exit").put("streamSettings",
            JSONObject().put("sockopt", JSONObject().put("dialerProxy", 42)))
        val legacy = node("exit").put("proxySettings",
            JSONObject().put("tag", "entry").put("transportLayer", "true"))
        for (exit in listOf(numeric, legacy)) {
            assertTrue(runCatching { XrayJsonImport.parse(config(exit, node("entry")), onChains = {}) }.isFailure)
        }
    }

    @Test fun subscriptionCannotFlattenChain() {
        assertTrue(runCatching { XrayJsonImport.parse(config(node("exit", "entry"), node("entry"))) }.isFailure)
    }
}
