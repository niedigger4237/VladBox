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
}
