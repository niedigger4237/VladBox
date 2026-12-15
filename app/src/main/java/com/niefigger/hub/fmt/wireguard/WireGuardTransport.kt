package com.niefigger.hub.fmt.wireguard

/** Match the NF Core transport admission policy without network lookups. */
fun wireGuardTransportError(transport: String, amnezia: Boolean, host: String,
                            port: Int, listenPort: Int, reserved: String, extraPeers: String): String? {
    if (transport in setOf("", "udp")) return null
    if (transport != "proton_tcp") return "Unsupported WireGuard transport"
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
        bean.serverPort, bean.wgListenPort, bean.reserved, bean.wgExtraPeers)?.let {
        throw IllegalArgumentException(it)
    }
}
