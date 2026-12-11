package com.niefigger.hub.fmt.socks

import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.util.network.toLink
import com.niefigger.hub.util.encoding.unUrlSafe
import com.niefigger.hub.util.encoding.urlSafe
import com.niefigger.hub.SingBoxOptions
import com.niefigger.hub.util.V2RayNgCompat
import com.niefigger.hub.util.Util
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Both v2rayN Base64 alphabets, with optional padding. Use the same
 * strict decoder for import and the standard-link ambiguity check. */
internal fun decodeLegacySocksBase64(value: String): String =
    Base64Codec.decode(value.replace('-', '+').replace('_', '/'))
        .toString(Charsets.UTF_8)

fun parseSOCKS(link: String): SOCKSBean {
    val scheme = link.substringBefore("://").lowercase(java.util.Locale.ROOT)
    require(scheme in setOf("socks", "socks4", "socks4a", "socks5")) { "Invalid SOCKS scheme" }
    val payload = link.substringAfter("://")
    // v2rayN also encodes the entire authority rather than just user info.
    val authority = payload.substringBefore('#')
    val legacy = if (scheme == "socks" && '@' !in authority && ':' !in authority) {
        runCatching { decodeLegacySocksBase64(authority) }.getOrNull()?.takeIf { decoded ->
            decoded.none { it.isISOControl() } && (decoded.substringAfterLast(':').toIntOrNull()?.let { it in 1..65535 } == true)
        }
    } else null
    val raw = ("http://" + (legacy ?: payload)).toHttpUrlOrNull()
        ?: error("Invalid SOCKS URI")
    val url = if (legacy != null) raw.newBuilder().encodedFragment(payload.substringAfter('#', "").ifBlank { null }).build() else raw
    require(url.encodedPath == "/" && url.query == null) { "Unsupported SOCKS URI path or query" }

    return SOCKSBean().apply {
        protocol = when (scheme) {
            "socks4" -> SOCKSBean.PROTOCOL_SOCKS4
            "socks4a" -> SOCKSBean.PROTOCOL_SOCKS4A
            else -> SOCKSBean.PROTOCOL_SOCKS5
        }
        name = url.fragment
        serverAddress = url.host
        serverPort = url.port
        username = url.username
        password = url.password
        require(protocol == SOCKSBean.PROTOCOL_SOCKS5 || password.isEmpty()) {
            "SOCKS4/4a does not support passwords"
        }
        // v2rayN user-info format (not the already decoded whole authority).
        if (legacy == null && protocol == SOCKSBean.PROTOCOL_SOCKS5 && password.isEmpty() && username.isNotEmpty()) {
            try {
                val n = decodeLegacySocksBase64(username)
                if (n.contains(":") && n.none { it.isISOControl() }) {
                    username = n.substringBefore(":")
                    password = n.substringAfter(":")
                }
            } catch (_: Exception) {
            }
        }
    }
}

fun SOCKSBean.toUri(): String {

    val builder = HttpUrl.Builder().scheme("http").host(serverAddress).port(serverPort)
    if (!username.isNullOrBlank()) builder.username(username)
    if (protocol == SOCKSBean.PROTOCOL_SOCKS5 && !password.isNullOrBlank()) builder.password(password)
    if (!name.isNullOrBlank()) builder.encodedFragment(name.urlSafe())
    return builder.toLink("socks${protocolVersionName()}")

}

fun SOCKSBean.toV2rayN(): String {

    var link = ""
    if (username.isNotBlank()) {
        link += username.urlSafe() + ":" + password.urlSafe() + "@"
    }
    link += "$serverAddress:$serverPort"
    link = "socks://" + V2RayNgCompat.encode(link)
    if (name.isNotBlank()) {
        link += "#" + name.urlSafe()
    }

    return link

}

fun buildSingBoxOutboundSocksBean(bean: SOCKSBean): SingBoxOptions.Outbound_SocksOptions {
    return SingBoxOptions.Outbound_SocksOptions().apply {
        type = "socks"
        com.niefigger.hub.fmt.v2ray.applyClientDialer(bean.outboundDialer, if (bean.protocol < SOCKSBean.PROTOCOL_SOCKS5) "tcp" else bean.outboundNetwork, _hack_config_map)
        server = bean.serverAddress
        server_port = bean.serverPort
        username = bean.username
        if (bean.protocol == SOCKSBean.PROTOCOL_SOCKS5) password = bean.password
        version = bean.protocolVersionName()
    }
}
