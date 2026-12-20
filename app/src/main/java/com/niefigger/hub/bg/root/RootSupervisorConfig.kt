package com.niefigger.hub.bg.root

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.Mode
import com.niefigger.hub.bg.root.RootDaemon.TUN_DEVICE
import com.niefigger.hub.bg.root.RootDaemon.HEV_TUN_DEVICE
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.logging.Logs

/** Native supervisor schema serialization. Runtime ownership and lazy private inputs stay in RootDaemon. */
internal fun RootDaemon.buildSupervisorConfig(mode: Mode, corePath: String, tproxyPort: Int, ipv6: Boolean, singBoxConfig: String, flowToken: String?, matcher: Boolean, downstreams: List<String>?, downstreamIpv6: List<String>, serviceControl: JsonObject, tetherDnsHijack: Boolean, gatewayDnsPort: Int?, schema: Int, owner: String, gson: Gson, matcherPath: () -> String, ignoredInterfaces: () -> List<String>, tunInterfacesFromConfig: (String) -> List<String>): String {
    require(gatewayDnsPort == null || (mode == Mode.TUN2SOCKS && tetherDnsHijack && downstreams != null &&
        gatewayDnsPort in 1024..65535)) { "Invalid HEV gateway DNS config" }
    val root = JsonObject()
    root.addProperty("schemaVersion", schema)
    root.addProperty("owner", owner)
    root.addProperty("coreType", "sing-box")
    root.addProperty("coreExecutablePath", corePath)
    root.addProperty("coreConfigPath", configPath)
    root.addProperty("statePath", statePath)
    root.addProperty("logPath", logPath)
    root.addProperty("mode", mode.wire)

    root.add("core", JsonObject().apply {
        addProperty("workingDirectory", runDir)
        addProperty("readinessTimeoutMilliseconds", 15000)
        add("ageSecretKey", JsonNull.INSTANCE)
    })

    // TUN mode: asteriskd requires the plain "global" policy, sing-box's auto_route/auto_redirect does the routing
    val perApp = mode != Mode.TUN && DataStore.proxyApps
    val uids = if (perApp) appUids() else emptyList()
    root.add("network", JsonObject().apply {
        addProperty("enableIpv6", ipv6)
        addProperty("disableSystemIpv6", !ipv6 && DataStore.rootDisableSystemIpv6)
        addProperty("enableLocalDns", false)
        // Optional extension: only emit for an eligible patched native mode.
        if (tetherDnsHijack) addProperty("nfTetherDnsHijack", true)
        if (gatewayDnsPort != null) addProperty("nfHevGatewayDnsPort", gatewayDnsPort)
        addProperty("enableFakeDns", false)
        add("fakeDnsIpv4Pool", JsonNull.INSTANCE)
        val ignored = if (mode == Mode.TUN) emptyList() else ignoredInterfaces()
        add("ignoredInterfaces", strings(ignored))
        add("virtualInterfaces", strings(if (mode == Mode.TUN2SOCKS) listOf(HEV_TUN_DEVICE) else emptyList()))
        val shared = if (mode == Mode.TUN) tunInterfacesFromConfig(singBoxConfig) else downstreams ?: tetherSelectors()
        Logs.i("ROOT hotspot interface count: ${shared.size}")
        add("hotspotInterfaces", strings(shared))
        add("proxyPrivateCidrs", strings(emptyList()))
        // as in AsteriskBOX: private/local ranges are never captured, otherwise hotspot clients lose DHCP/gateway
        // traffic (their Wi-Fi drops); TUN mode leaves it to sing-box auto_route
        val localTetherV6 = if (mode in listOf(Mode.TUN2SOCKS, Mode.TPROXY, Mode.BPF2SOCKS) && ipv6 && downstreams != null)
            downstreamIpv6 else emptyList()
        if (localTetherV6.isNotEmpty()) Logs.i("ROOT ${mode.wire}: local tether IPv6 exclusion count=${localTetherV6.size}")
        add("bypassPrivateCidrs", strings(if (mode == Mode.TUN) emptyList() else
            (DEFAULT_BYPASS_CIDRS.filter { ipv6 || ':' !in it } + localTetherV6).distinct()))
        add("appPolicy", JsonObject().apply {
            addProperty(
                "mode",
                if (!perApp || uids.isEmpty()) "global" else if (DataStore.bypass) "blacklist" else "whitelist"
            )
            add("uids", ints(if (perApp) uids else emptyList()))
            add("bypassUids", ints(if (mode == Mode.TUN) emptyList() else listOf(android.os.Process.myUid())))
            add("directCidrPathV4", JsonNull.INSTANCE)
            add("directCidrPathV6", JsonNull.INSTANCE)
        })
    })

    root.add("modeOptions", JsonObject().apply {
        if (mode == Mode.TPROXY) addProperty("transparentPort", tproxyPort) else add("transparentPort", JsonNull.INSTANCE)
        if (mode == Mode.TUN) addProperty("tunnelName", TUN_DEVICE) else add("tunnelName", JsonNull.INSTANCE)
    })
    root.add("matcher", if (matcher) JsonObject().apply {
        addProperty("executablePath", matcherPath())
    } else JsonNull.INSTANCE)
    root.add("helper", when (mode) {
        Mode.TUN2SOCKS -> JsonObject().apply {
            addProperty("type", "hev-socks5-tunnel")
            addProperty("executablePath", hevBinary.absolutePath)
            addProperty("socksHost", "127.0.0.1")
            addProperty("socksPort", DataStore.socksPort)
            if (flowToken != null) addProperty("flowMetadataToken", flowToken)
            addProperty("tunnelName", HEV_TUN_DEVICE)
            addProperty("mtu", DataStore.mtu.coerceIn(1280, 65535))
            addProperty("ipv4Address", "198.18.0.1")
            if (ipv6) addProperty("ipv6Address", "fc00:18::1") else add("ipv6Address", JsonNull.INSTANCE)
            addProperty("multiQueue", DataStore.rootHevMultiQueue)
            addProperty("tcpFastOpen", DataStore.rootHevTcpFastOpen)
            addProperty("tcpReadWriteTimeoutMilliseconds", 300000)
            addProperty("udpReadWriteTimeoutMilliseconds", 60000)
        }
        Mode.BPF2SOCKS -> JsonObject().apply {
            addProperty("type", "bpf2socks")
            addProperty("executablePath", bpfBinary.absolutePath)
            addProperty("bridgeListenAddress", "0.0.0.0")
            addProperty("bridgePort", DataStore.bpfBridgePort)
            addProperty("socksHost", "127.0.0.1")
            addProperty("socksPort", DataStore.socksPort)
            if (flowToken != null) addProperty("flowMetadataToken", flowToken)
            addProperty("workerCount", 0)
            addProperty("tcpBufferSize", 0)
            addProperty("maxTcpSessions", 4096)
            addProperty("connectTimeoutMilliseconds", 10000)
            addProperty("tcpIdleTimeoutMilliseconds", 300000)
            addProperty("udpSocketBufferSize", 262144)
            addProperty("udpBatchSize", 32)
            addProperty("maxUdpSessions", 4096)
            addProperty("maxUdpBindings", 16384)
            addProperty("udpIdleTimeoutMilliseconds", 60000)
            addProperty("maxUdpPendingBytes", 4194304)
            addProperty("dnsTransactionTimeoutMilliseconds", 5000)
        }
        else -> JsonNull.INSTANCE
    })

    // Without a native recovery pause contract, a retained WireGuard
    // core could keep running recovery during an intentional policy STOP.
    val nativeServiceControl = serviceControl.deepCopy()
    nativeServiceControl.remove("nfFullCycle")
    if (RootServiceControlCyclePolicy.requiresFullCycle(
            mode != Mode.TUN, nativeServiceControl.get("enabled")?.asBoolean == true, singBoxConfig))
        nativeServiceControl.addProperty("nfFullCycle", true)
    root.add("serviceControl", nativeServiceControl)
    root.add("dnsEnhancement", JsonNull.INSTANCE)
    root.add("runtimeEventReceiver", JsonNull.INSTANCE)
    return gson.toJson(root) + "\n"
}

private val DEFAULT_BYPASS_CIDRS = listOf(
    "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
    "192.0.0.0/24", "192.0.2.0/24", "192.88.99.0/24", "192.168.0.0/16",
    "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4",
    "255.255.255.255/32", "::/128", "::1/128", "::ffff:0:0/96", "100::/64",
    "64:ff9b::/96", "2001::/32", "2001:10::/28", "2001:20::/28", "2001:db8::/32",
    "2002::/16", "fc00::/7", "fe80::/10", "ff00::/8",
)

private fun strings(list: List<String>) = JsonArray().also { a -> list.forEach { a.add(it) } }
private fun ints(list: List<Int>) = JsonArray().also { a -> list.forEach { a.add(it) } }
