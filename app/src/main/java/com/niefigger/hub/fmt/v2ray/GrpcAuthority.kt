package com.niefigger.hub.fmt.v2ray

import java.net.URI

internal class XrayMemberField(name: String) : IllegalArgumentException("Unsupported Xray member field") {
    // Unknown JSON keys may contain credentials too.
    val safeName = name.takeIf { it in setOf("authority", "mode", "multiMode", "serviceName",
        "idle_timeout", "health_check_timeout", "permit_without_stream", "dialerProxy",
        "allowInsecure", "publicKey", "shortId", "security", "network", "proxySettings") } ?: "unknown"
}

internal fun checkedGrpcAuthority(value: String): String {
    if (value.isEmpty()) return value
    val uri = runCatching { URI("https://$value") }.getOrNull()
    if (value.length > 261 || uri?.host == null || uri.rawAuthority != value || uri.userInfo != null ||
        '%' in value || value.endsWith(':') || (uri.port != -1 && uri.port !in 1..65535)) {
        throw XrayMemberField("authority")
    }
    return value
}
