package com.niefigger.hub.ui.compose

import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.bg.root.RootShell.Access
import org.junit.Assert.*
import org.junit.Test

class SettingsVisibilityPolicyTest {
    private val modes = listOf("vpn", "root_tproxy", "root_tun2socks", "root_bpf2socks", "root_tun")
    private fun visible(key: String?, mode: String, access: Access = Access.GRANTED,
                        bootstrap: String = "custom", dns: String = "remote_preferred",
                        tun: String = "manual", ipv6: Int = IPv6Mode.ENABLE) =
        SettingsVisibilityPolicy.visible(key, mode, access, { bootstrap }, { dns }, { tun }, { ipv6 })

    @Test fun modeSpecificSettingsMatchOriginalFiveModeMatrix() {
        val expected = mapOf(
            "enableFakeDns" to setOf("vpn"),
            "dnsCacheStorage" to setOf("vpn"),
            "dnsCacheClear" to setOf("vpn"),
            "dnsRootCacheStorage" to modes.drop(1).toSet(),
            "dnsRootCacheClear" to modes.drop(1).toSet(),
            "rootTproxyPort" to setOf("root_tproxy"),
            "bpfBridgePort" to setOf("root_bpf2socks"),
            "rootTunInterfaces" to setOf("root_tun"),
            "rootTunBypassRuleSets" to setOf("root_tun"),
            "rootHevMultiQueue" to setOf("root_tun2socks"),
            "rootHevTcpFastOpen" to setOf("root_tun2socks"),
            "rootFlowMetadata" to setOf("root_tun2socks", "root_bpf2socks"),
            "rootEbpfMatcher" to setOf("root_tproxy", "root_tun2socks"),
            "rootIgnoredInterfaces" to modes.drop(1).toSet(),
            "serviceControl" to modes.drop(1).toSet(),
            "startOnBoot" to modes.drop(1).toSet(),
            "rootDisableSystemIpv6" to modes.drop(1).toSet(),
            "meteredNetwork" to setOf("vpn"),
            "appendHttpProxy" to setOf("vpn"),
            "vpnInPlaceNetworkRefresh" to setOf("vpn"),
            "tunImplementation" to setOf("vpn", "root_tun", "root_tun2socks"),
            "mtu" to setOf("vpn", "root_tun", "root_tun2socks"),
        )
        for ((key, allowed) in expected) for (mode in modes) {
            assertEquals("$key/$mode", mode in allowed, visible(key, mode))
            assertEquals("$key/$mode/unknown root", mode in allowed, visible(key, mode, Access.UNKNOWN))
        }
    }

    @Test fun unavailableRootHidesRootOnlyAndTetherOptionsEvenInVpn() {
        val keys = listOf("rootTproxyPort", "bpfBridgePort", "rootTunInterfaces", "rootTunBypassRuleSets",
            "rootHevMultiQueue", "rootHevTcpFastOpen", "rootFlowMetadata", "rootEbpfMatcher",
            "rootIgnoredInterfaces", "tetherWifi", "tetherBluetooth", "tetherUsb", "tetherEthernet",
            "tetherCustom", "serviceControl", "startOnBoot", "rootDisableSystemIpv6",
            "dnsRootCacheStorage", "dnsRootCacheClear")
        for (key in keys) for (mode in modes) assertFalse("$key/$mode", visible(key, mode, Access.UNAVAILABLE))
        for (key in keys.filter { it.startsWith("tether") }) for (mode in modes) {
            assertTrue("$key/$mode", visible(key, mode, Access.GRANTED))
            assertTrue("$key/$mode", visible(key, mode, Access.UNKNOWN))
        }
        assertTrue(visible("dnsCacheStorage", "vpn", Access.UNAVAILABLE))
    }

    @Test fun dnsVisibilityDependsOnRelevantStoredPresetOnly() {
        for (mode in modes) {
            for (key in listOf("dnsBootstrapAddress", "dnsBootstrapTlsName")) {
                assertTrue(visible(key, mode))
                assertFalse(visible(key, mode, bootstrap = "quad9"))
            }
            for (key in listOf("remoteDnsPreset", "remoteDns")) {
                assertTrue(visible(key, mode))
                assertFalse(visible(key, mode, dns = "direct_only"))
            }
        }
    }

    @Test fun manualVpnSubnetVisibilityPreservesAllIpv6Modes() {
        for (ipv6 in listOf(IPv6Mode.DISABLE, IPv6Mode.ENABLE, IPv6Mode.PREFER, IPv6Mode.ONLY)) {
            assertEquals(ipv6 != IPv6Mode.ONLY, visible("tunAddressMode", "vpn", ipv6 = ipv6))
            assertEquals(ipv6 != IPv6Mode.ONLY, visible("tunIpv4Subnet", "vpn", ipv6 = ipv6))
            assertEquals(ipv6 != IPv6Mode.DISABLE && ipv6 != IPv6Mode.ONLY,
                visible("tunIpv6Subnet", "vpn", ipv6 = ipv6))
            assertFalse(visible("tunIpv4Subnet", "vpn", tun = "auto", ipv6 = ipv6))
            assertFalse(visible("tunIpv6Subnet", "vpn", tun = "auto", ipv6 = ipv6))
            for (mode in modes.drop(1)) {
                assertFalse(visible("tunAddressMode", mode, ipv6 = ipv6))
                assertFalse(visible("tunIpv4Subnet", mode, ipv6 = ipv6))
                assertFalse(visible("tunIpv6Subnet", mode, ipv6 = ipv6))
            }
        }
    }

    @Test fun preferenceReadsStayLazyAndKeepRepeatedIpv6ReadOrder() {
        val calls = mutableListOf<String>()
        fun check(key: String?, mode: String, tun: String = "manual", ipv6: Int = IPv6Mode.ENABLE,
                  access: Access = Access.GRANTED): Boolean = SettingsVisibilityPolicy.visible(
            key, mode, access,
            { calls.add("bootstrap"); "custom" },
            { calls.add("dns"); "direct_only" },
            { calls.add("tun"); tun },
            { calls.add("ipv6"); ipv6 })
        assertTrue(check(null, "vpn"))
        assertTrue(check("other", "vpn"))
        assertFalse(check("tunIpv6Subnet", "root_tun"))
        assertFalse(check("tetherWifi", "vpn", access = Access.UNAVAILABLE))
        assertTrue(calls.isEmpty())
        assertFalse(check("tunIpv6Subnet", "vpn", tun = "auto"))
        assertEquals(listOf("tun"), calls)
        calls.clear()
        assertFalse(check("tunIpv6Subnet", "vpn", ipv6 = IPv6Mode.DISABLE))
        assertEquals(listOf("tun", "ipv6"), calls)
        calls.clear()
        assertTrue(check("tunIpv6Subnet", "vpn"))
        assertEquals(listOf("tun", "ipv6", "ipv6"), calls)
        calls.clear()
        assertTrue(check("dnsBootstrapAddress", "vpn"))
        assertFalse(check("remoteDns", "vpn"))
        assertEquals(listOf("bootstrap", "dns"), calls)
    }

    @Test fun unknownModesRetainPrefixAndDefaultBehavior() {
        assertTrue(visible("unrecognizedSetting", "future"))
        assertTrue(visible(null, "future"))
        assertFalse(visible("tetherUsb", "future"))
        assertTrue(visible("tetherUsb", "root_future"))
        assertTrue(visible("startOnBoot", "root_future"))
        assertFalse(visible("rootTproxyPort", "root_future"))
    }

    @Test fun settingsStateKeepsRootCheckAndNavigationSemantics() {
        val model = SettingsViewModel()
        assertEquals(SettingsUiState(), model.state.value)
        model.select("dns")
        model.search("cache")
        assertTrue(model.beginRootCheck())
        assertFalse(model.beginRootCheck())
        model.finishRootCheck(Access.UNKNOWN)
        assertEquals(SettingsUiState(revision = 1, category = "dns", query = "cache"), model.state.value)
        model.refresh()
        model.select(null)
        assertEquals(SettingsUiState(revision = 2), model.state.value)
        assertTrue(model.beginRootCheck())
        model.finishRootCheck(Access.GRANTED)
        assertEquals(SettingsUiState(revision = 3, rootAccess = Access.GRANTED), model.state.value)
    }

    @Test fun drawerStatePreservesExistingMutableFlowContract() {
        val model = DrawerViewModel()
        assertEquals(com.niefigger.hub.R.id.nav_configuration, model.selection.value)
        assertTrue(model.trafficVisible.value)
        model.selection.value = 123
        model.trafficVisible.value = false
        assertEquals(123, model.selection.value)
        assertFalse(model.trafficVisible.value)
    }
}
