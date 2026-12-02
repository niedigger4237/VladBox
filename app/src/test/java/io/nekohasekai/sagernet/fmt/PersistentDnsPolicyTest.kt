package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class PersistentDnsPolicyTest {
    private val config = """{"dns":{"servers":[{"tag":"dns-direct","type":"https","server":"1.1.1.1"}]},"outbounds":[{"type":"vless","tag":"proxy","server":"example.org"}]}"""

    @Test fun scopeChangesWithProviderAndProfile() {
        val a = PersistentDnsPolicy.scope(config, 1, "default", "")
        assertNotNull(a)
        assertEquals(a, PersistentDnsPolicy.scope(config, 1, "default", ""))
        assertNotEquals(a, PersistentDnsPolicy.scope(config.replace("1.1.1.1", "9.9.9.9"), 1, "default", ""))
        assertNotEquals(a, PersistentDnsPolicy.scope(config, 2, "default", ""))
        assertNotEquals(a, PersistentDnsPolicy.scope(config, 1, "other", ""))
        assertNotEquals(a, PersistentDnsPolicy.scope(config, 1, "default", "clear"))
    }

    @Test fun explicitCacheAndDynamicOutboundsExcluded() {
        assertNull(PersistentDnsPolicy.scope(config.dropLast(1) + ""","experimental":{"cache_file":{"enabled":true}}}""", 1, "default", ""))
        assertNull(PersistentDnsPolicy.scope(config.replace("vless", "selector"), 1, "default", ""))
        assertNull(PersistentDnsPolicy.scope(config.replace("vless", "urltest"), 1, "default", ""))
    }

    @Test fun scopeChangesWhenLocalRuleSetIsReplacedAtSamePath() {
        val file = java.nio.file.Files.createTempFile("dns-scope-", ".srs").toFile()
        try {
            val root = com.google.gson.JsonParser.parseString(config).asJsonObject
            root.add("route", com.google.gson.JsonObject().apply {
                add("rule_set", com.google.gson.JsonArray().apply {
                    add(com.google.gson.JsonObject().apply {
                        addProperty("type", "local")
                        addProperty("tag", "geoip:ru")
                        addProperty("format", "binary")
                        addProperty("path", file.absolutePath)
                    })
                })
            })
            file.writeText("abc")
            val before = PersistentDnsPolicy.scope(root.toString(), 1, "default", "")
            assertNotNull(before)
            assertNull(PersistentDnsPolicy.scope(root.toString(), 1, "default", "", autonomousRestart = true))
            assertEquals(before, PersistentDnsPolicy.scope(root.toString(), 1, "default", ""))
            val stamp = file.lastModified()
            file.writeText("xyz")
            file.setLastModified(stamp)
            val after = PersistentDnsPolicy.scope(root.toString(), 1, "default", "")
            assertNotNull(after)
            assertNotEquals(before, after)
            assertTrue(file.delete())
            assertNull(PersistentDnsPolicy.scope(root.toString(), 1, "default", ""))
        } finally {
            file.delete()
        }
    }

    @Test fun remoteRuleSetsUseMemoryAndInlineRuleSetsRemainSupported() {
        val remote = config.dropLast(1) + ""","route":{"rule_set":[{"type":"remote","tag":"dynamic","url":"https://example.org/rules.srs","format":"binary"}]}}"""
        assertNull(PersistentDnsPolicy.scope(remote, 1, "default", ""))
        val inline = config.dropLast(1) + ""","route":{"rule_set":[{"type":"inline","tag":"static","rules":[{"domain_suffix":["example.org"]}]}]}}"""
        assertNotNull(PersistentDnsPolicy.scope(inline, 1, "default", ""))
        assertNotNull(PersistentDnsPolicy.scope(inline, 1, "default", "", autonomousRestart = true))
        assertNotNull(PersistentDnsPolicy.scope(config, 1, "default", "", autonomousRestart = true))
    }

    @Test fun vpnDiskScopeSeparatesNetworkBootAndResolverIdentity() {
        val original = PersistentDnsPolicy.NetworkScope(12, 123L, "wlan0",
            listOf("192.0.2.1", "192.0.2.2"), false, null)
        fun scope(network: PersistentDnsPolicy.NetworkScope?) =
            PersistentDnsPolicy.vpnScope(config, 1, "default", "", network)
        val first = scope(original)
        assertNotNull(first)
        assertEquals(first, scope(original.copy()))
        assertNotEquals(first, PersistentDnsPolicy.scope(config, 1, "default", ""))
        for (changed in listOf(original.copy(bootCount = 13), original.copy(handle = 456L),
            original.copy(interfaceName = "rmnet0"), original.copy(servers = original.servers.reversed()),
            original.copy(servers = listOf("192.0.2.3")), original.copy(privateDnsActive = true),
            original.copy(privateDnsName = "dns.example"))) {
            assertNotNull(scope(changed))
            assertNotEquals(first, scope(changed))
        }
        assertNull(scope(null))
        assertNull(scope(original.copy(bootCount = -1)))
        assertNull(scope(original.copy(handle = 0)))
        assertNull(scope(original.copy(interfaceName = "")))
        assertNull(scope(original.copy(servers = emptyList())))
    }

    @Test fun vpnPersistentScopeRequiresNetworkReset() {
        val network = PersistentDnsPolicy.NetworkScope(12, 123L, "wlan0",
            listOf("192.0.2.1"), false, null)
        assertNotNull(PersistentDnsPolicy.vpnScope(config, 1, "default", "", network,
            networkResetEnabled = true))
        assertNull(PersistentDnsPolicy.vpnScope(config, 1, "default", "", network,
            networkResetEnabled = false))
    }

    @Test fun rootPersistentScopeRequiresInteractiveKnownNetwork() {
        val wifi = PersistentDnsPolicy.NetworkScope(12, 123L, "wlan0",
            listOf("192.0.2.1"), false, null)
        fun root(network: PersistentDnsPolicy.NetworkScope?, autonomous: Boolean = false,
                 generation: String = "root:tun:core:") =
            PersistentDnsPolicy.rootScope(config, 1, "default", generation, network, autonomous)
        val first = root(wifi)
        assertNotNull(first)
        assertEquals(first, root(wifi.copy()))
        assertNotEquals(first, root(wifi.copy(handle = 456L, interfaceName = "rmnet0")))
        assertNotEquals(first, root(wifi.copy(bootCount = 13)))
        assertNotEquals(first, root(wifi.copy(privateDnsActive = true)))
        assertNotEquals(first, root(wifi, generation = "root:mixed:core:"))
        assertNull(root(null))
        assertNull(root(wifi.copy(servers = emptyList())))
        assertNull(root(wifi, autonomous = true))
    }


    @Test fun invalidatedNetworkGenerationCannotReuseScopeAfterReturningToWifi() {
        val wifi = PersistentDnsPolicy.NetworkScope(12, 123L, "wlan0",
            listOf("192.0.2.1"), false, null)
        val mobile = wifi.copy(handle = 456L, interfaceName = "rmnet0")
        val before = PersistentDnsPolicy.vpnScope(config, 1, "default", "a", wifi)
        assertNotNull(before)
        assertNotEquals(before, PersistentDnsPolicy.vpnScope(config, 1, "default", "b", mobile))
        assertNotEquals(before, PersistentDnsPolicy.vpnScope(config, 1, "default", "c", wifi))
        val rootBefore = PersistentDnsPolicy.rootScope(config, 1, "default", "root:a", wifi, false)
        assertNotNull(rootBefore)
        assertNotEquals(rootBefore, PersistentDnsPolicy.rootScope(config, 1, "default", "root:b", wifi, false))
    }

    @Test fun rootBootHandoverDoesNotInvalidateMemoryOnlyBootSnapshot() {
        assertTrue(PersistentDnsPolicy.invalidateRootScopeOnHandover(true, false))
        assertFalse(PersistentDnsPolicy.invalidateRootScopeOnHandover(true, true))
        assertFalse(PersistentDnsPolicy.invalidateRootScopeOnHandover(false, false))
        assertFalse(PersistentDnsPolicy.invalidateRootScopeOnHandover(false, true))
    }
}
