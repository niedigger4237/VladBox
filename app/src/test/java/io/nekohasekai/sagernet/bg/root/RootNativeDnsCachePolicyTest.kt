package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootNativeDnsCachePolicyTest {
    private val core = "a".repeat(64)
    private val config = """{"dns":{},"outbounds":[{"type":"vless"}],"route":{"rule_set":[{"type":"local","path":"/data/rules.srs"}]}}"""
    private fun scope(json: String = config, mode: String = "tun", hash: String = core,
                      generation: String = "", managed: Boolean = true, bundled: Boolean = true,
                      persistent: Boolean = true, selector: Boolean = false,
                      external: Boolean = false) = RootNativeDnsCachePolicy.scope(
        json, mode, hash, generation, managed, bundled, persistent, selector, external)

    @Test fun supportsAllRootModesAndLocalRulesWithoutAppNetworkSnapshot() {
        val expected = scope()
        assertNotNull(expected)
        for (mode in listOf("tproxy", "tun2socks", "bpf2socks", "tun")) {
            assertEquals(expected, scope(mode = mode))
        }
        assertEquals(expected, scope(json = """{"dns":{},"outbounds":[{"type":"direct"}]}"""))
        assertNotEquals(expected, scope(generation = "clear"))
        assertNotEquals(expected, scope(hash = "b".repeat(64)))
    }

    @Test fun excludesUnsupportedOrUserOwnedConfigurations() {
        assertNull(scope(mode = "vpn"))
        assertNull(scope(managed = false))
        assertNull(scope(bundled = false))
        assertNull(scope(persistent = false))
        assertNull(scope(selector = true))
        assertNull(scope(external = true))
        assertNull(scope(hash = "unknown"))
        for (json in listOf(
            """{"dns":{"disable_cache":true}}""",
            """{"dns":{"disable_expire":true}}""",
            """{"dns":{},"experimental":{"cache_file":{}}}""",
            """{"dns":{},"outbounds":[{"type":"selector"}]}""",
            """{"dns":{},"route":{"rule_set":[{"type":"remote"}]}}""",
            """{"dns":{},"providers":[{}]}""",
            """{"dns":{},"network_namespaces":[{}]}""",
            """{"dns":{},"certificate_providers":[{}]}""",
            """{"dns":{},"services":[{}]}""",
            """{"dns":{},"route":{"rule_set":[{"type":"unknown"}]}}""",
            "{}", "invalid"
        )) assertNull(json, scope(json = json))
    }

    @Test fun storageFenceIsIndependentOfTemporaryProfileAdmission() {
        val fence = RootNativeDnsCachePolicy.storageScope(core, "")
        assertEquals(scope(), fence)
        assertNull(scope(selector = true))
        assertNull(scope(external = true))
        assertNotEquals(fence, RootNativeDnsCachePolicy.storageScope(core, "clear"))
        assertNotEquals(fence, RootNativeDnsCachePolicy.storageScope("b".repeat(64), ""))
        assertNull(RootNativeDnsCachePolicy.storageScope("unknown", ""))
    }

    @Test fun preparedConfigUsesNativeOptInAndStableCacheId() {
        val marker = requireNotNull(scope())
        val directory = "/data/user/0/com.niefigger.hub/files/niefiggerhub/nf-dns-cache-v1"
        val original = """{"dns":{"final":"remote"},"experimental":{"clash_api":{"secret":"keep"}}}"""
        val prepared = requireNotNull(RootNativeDnsCachePolicy.preparedConfig(original, directory, marker))
        val root = com.google.gson.JsonParser.parseString(prepared).asJsonObject
        val dns = root.getAsJsonObject("dns")
        assertTrue(dns.get("nf_root_persistent_dns").asBoolean)
        assertEquals("remote", dns.get("final").asString)
        val experimental = root.getAsJsonObject("experimental")
        assertEquals("keep", experimental.getAsJsonObject("clash_api").get("secret").asString)
        val cache = experimental.getAsJsonObject("cache_file")
        assertEquals("$directory/cache.db", cache.get("path").asString)
        assertEquals(marker, cache.get("cache_id").asString)
        assertTrue(cache.get("enabled").asBoolean)
        assertTrue(cache.get("store_dns").asBoolean)
        assertFalse(cache.get("store_fakeip").asBoolean)
        assertNull(RootNativeDnsCachePolicy.preparedConfig(prepared, directory, marker))
        assertNull(RootNativeDnsCachePolicy.preparedConfig(original, directory, "invalid"))
        assertNull(RootNativeDnsCachePolicy.preparedConfig(original, "/wrong", marker))
        assertNull(RootNativeDnsCachePolicy.preparedConfig("""{"dns":{"disable_expire":true}}""", directory, marker))
    }
}
