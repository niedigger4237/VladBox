package com.niefigger.hub.ui.compose

import com.niefigger.hub.IPv6Mode
import com.niefigger.hub.bg.root.RootShell.Access

/** Visibility rules with lazy preference reads, preserving short-circuit evaluation. */
internal object SettingsVisibilityPolicy {
    private val rootOnlySettings = setOf(
        "rootTproxyPort", "bpfBridgePort", "rootTunInterfaces", "rootTunBypassRuleSets",
        "rootHevMultiQueue", "rootHevTcpFastOpen", "rootFlowMetadata", "rootEbpfMatcher",
        "rootIgnoredInterfaces", "tetherWifi", "tetherBluetooth", "tetherUsb", "tetherEthernet",
        "tetherCustom", "serviceControl", "startOnBoot",
        "rootDisableSystemIpv6", "dnsRootCacheStorage", "dnsRootCacheClear"
    )

    fun visible(
        key: String?,
        mode: String,
        access: Access,
        dnsBootstrapPreset: () -> String,
        dnsMain: () -> String,
        tunAddressMode: () -> String,
        ipv6Mode: () -> Int,
    ): Boolean {
        if (access == Access.UNAVAILABLE && key in rootOnlySettings) return false
        return when (key) {
        "enableFakeDns" -> mode == "vpn"
        "dnsCacheStorage", "dnsCacheClear" -> mode == "vpn"
        "dnsRootCacheStorage", "dnsRootCacheClear" -> mode.startsWith("root_")
        "dnsBootstrapAddress", "dnsBootstrapTlsName" -> dnsBootstrapPreset() == "custom"
        "remoteDnsPreset", "remoteDns" -> dnsMain() != "direct_only"
        "tunAddressMode" -> mode == "vpn" && ipv6Mode() != IPv6Mode.ONLY
        "tunIpv4Subnet" -> mode == "vpn" && tunAddressMode() == "manual" && ipv6Mode() != IPv6Mode.ONLY
        "tunIpv6Subnet" -> mode == "vpn" && tunAddressMode() == "manual" && ipv6Mode() != IPv6Mode.DISABLE && ipv6Mode() != IPv6Mode.ONLY
        "rootTproxyPort" -> mode == "root_tproxy"
        "bpfBridgePort" -> mode == "root_bpf2socks"
        "rootTunInterfaces", "rootTunBypassRuleSets" -> mode == "root_tun"
        "rootHevMultiQueue", "rootHevTcpFastOpen" -> mode == "root_tun2socks"
        "rootFlowMetadata" -> mode == "root_tun2socks" || mode == "root_bpf2socks"
        "rootEbpfMatcher" -> mode == "root_tproxy" || mode == "root_tun2socks"
        "rootIgnoredInterfaces" -> mode.startsWith("root_")
        "tetherWifi", "tetherBluetooth", "tetherUsb", "tetherEthernet", "tetherCustom" ->
            mode == "vpn" || mode.startsWith("root_")
        "serviceControl", "startOnBoot", "rootDisableSystemIpv6" -> mode.startsWith("root_")
        "meteredNetwork", "appendHttpProxy", "vpnInPlaceNetworkRefresh" -> mode == "vpn"
        "tunImplementation", "mtu" -> mode == "vpn" || mode == "root_tun" || mode == "root_tun2socks"
        else -> true
    }
    }
}
