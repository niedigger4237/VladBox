package com.niefigger.hub.fmt.wireguard

fun isProtonStreamTransport(transport: String) = transport == "proton_tcp" || transport == "proton_tcp_byedpi" || transport == "proton_stealth"

private fun validStealthName(name: String): Boolean {
    if (name == "auto") return true
    if (name.length !in 1..253 || '.' !in name || name.matches(Regex("[0-9.]+"))) return false
    return name.split('.').all { it.length in 1..63 && it.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?")) }
}

/** Match the NF Core transport admission policy without network lookups. */
fun wireGuardTransportError(transport: String, amnezia: Boolean, host: String,
                            port: Int, listenPort: Int, reserved: String, extraPeers: String, stealthName: String = "", stealthRecordFragment: Boolean = false,
                            stealthPadding: Int = 0, stealthFragment: Boolean = false,
                            stealthFingerprint: String = "", stealthTimeout: Int = 0, tcpStrategy: String = ""): String? {
    if (tcpStrategy !in setOf("", "baseline", "split", "split_multi", "adaptive") || (tcpStrategy.isNotEmpty() && transport != "proton_tcp_byedpi")) return "Invalid Proton TCP strategy"
    if (transport != "proton_stealth" && (stealthName.isNotEmpty() || stealthRecordFragment || stealthPadding != 0 || stealthFragment || stealthFingerprint.isNotEmpty() || stealthTimeout != 0)) return "Stealth TLS settings require Proton Stealth"
    if (transport == "proton_stealth" && !validStealthName(stealthName)) return "Invalid Proton Stealth SNI"
    if (transport == "proton_stealth") {
        if (stealthPadding !in 0..1024) return "Invalid Stealth padding"
        if (stealthTimeout != 0 && stealthTimeout !in 2..30) return "Invalid Stealth TLS timeout"
        if (stealthFingerprint !in setOf("", "auto", "chrome_133", "chrome_120_pq", "chrome_115_pq", "go")) return "Invalid Stealth fingerprint"
        if (stealthFingerprint == "go" && stealthPadding != 0) return "Stealth padding requires uTLS"
    }
    if (transport in setOf("", "udp")) return null
    if (!isProtonStreamTransport(transport)) return "Unsupported WireGuard transport"
    if (amnezia) return "Proton TCP does not support AmneziaWG"
    if (listenPort != 0) return "Proton TCP requires listen port zero"
    if (runCatching { org.json.JSONArray(extraPeers.ifBlank { "[]" }).length() }.getOrNull() != 0)
        return "Proton TCP requires one peer"
    if (reserved.isNotBlank() && reservedBytes(reserved)?.all { it == 0 } != true)
        return "Proton TCP requires zero Reserved bytes"
    // InetAddress is called only after a literal-only lexical gate; IPv4
    // is parsed manually to reject shorthand and avoid DNS entirely.
    val ip = host.removeSurrounding("[", "]")
    val valid = if (':' in ip) {
        ip.matches(Regex("[0-9a-fA-F:.]+")) &&
            runCatching { !java.net.InetAddress.getByName(ip).isAnyLocalAddress }.getOrDefault(false)
    } else {
        val parts = ip.split('.')
        parts.size == 4 && parts.all { part ->
            part.matches(Regex("0|[1-9][0-9]{0,2}")) && (part.toIntOrNull() ?: -1) in 0..255
        } && ip != "0.0.0.0"
    }
    if (!valid || port !in 1..65535) return "Proton TCP requires an IP address and TCP port"
    return null
}

fun requireValidWireGuardTransport(bean: WireGuardBean) {
    wireGuardTransportError(bean.wgTransport.orEmpty(), bean.isAmnezia, bean.serverAddress,
        bean.serverPort, bean.wgListenPort, bean.reserved, bean.wgExtraPeers, bean.wgStealthServerName.orEmpty(), bean.wgStealthRecordFragment,
        bean.wgStealthPadding, bean.wgStealthFragment, bean.wgStealthFingerprint.orEmpty(), bean.wgStealthTimeout, bean.wgTcpByeDpiStrategy.orEmpty())?.let {
        throw IllegalArgumentException(it)
    }
}
