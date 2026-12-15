package com.niefigger.hub.fmt.config

import com.niefigger.hub.util.encoding.Base64Codec
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.Inet6Address

/** Admission for WP Toolkit's pre-enrolled NF Core outbound fragments.
 * The core independently validates DER and the curve during construction.
 * Never allow an imported MASQUE fragment to fall through to enrollment.
 */
internal object MasqueImport {
    fun isMasque(node: JSONObject) = node.opt("type") == "masque"

    fun containsMasque(value: Any?): Boolean = when (value) {
        is JSONObject -> isMasque(value) ||
            value.optJSONArray("outbounds")?.let(::containsMasque) == true
        is JSONArray -> (0 until value.length()).any { containsMasque(value.opt(it)) }
        else -> false
    }

    private fun requirePort(node: JSONObject, field: String) {
        val port = node.opt(field)
        require(port is Number && port.toDouble() == port.toInt().toDouble() &&
            port.toInt() in 1..65535) { "Invalid MASQUE port" }
    }

    private fun ip(value: String, family: Int? = null, hostPrefix: Boolean = false) {
        val parts = value.split('/')
        require(parts.size == 1 || (hostPrefix && parts.size == 2 &&
            parts[1] == if (family == 4) "32" else "128")) { "Invalid MASQUE address prefix" }
        val host = parts[0]
        val isV6 = ':' in host
        require(family == null || (family == 6) == isV6) { "Invalid MASQUE address family" }
        if (isV6) {
            require(host.matches(Regex("[0-9a-fA-F:]{2,39}"))) { "Invalid MASQUE IPv6 address" }
            // A colon-containing numeric literal cannot cause a hostname lookup.
            val address = runCatching { InetAddress.getByName(host) }.getOrNull()
            require(address is Inet6Address && !address.isAnyLocalAddress &&
                !address.isLoopbackAddress && !address.isLinkLocalAddress &&
                !address.isMulticastAddress) { "Invalid MASQUE IPv6 address" }
        } else {
            val words = host.split('.')
            require(words.size == 4 && words.all {
                it.matches(Regex("0|[1-9][0-9]{0,2}")) && it.toInt() in 0..255
            }) { "Invalid MASQUE IPv4 address" }
            require(words[0].toInt() in 1..223 && words[0] != "127" &&
                !(words[0] == "169" && words[1] == "254")) { "Invalid MASQUE IPv4 address" }
        }
    }

    private fun text(node: JSONObject, key: String): String =
        (node.opt(key) as? String)?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing MASQUE field: $key")

    private fun flag(node: JSONObject, key: String): Boolean {
        if (!node.has(key)) return false
        val value = node.opt(key)
        require(value is Boolean) { "Invalid MASQUE flag: $key" }
        return value
    }

    private fun key(credentials: JSONObject, field: String) {
        val value = text(credentials, field)
        require(value.length in 1..2048) { "Invalid MASQUE key" }
        val decoded = runCatching { Base64Codec.decode(value) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid MASQUE key")
        try {
            require(decoded.isNotEmpty() && Base64Codec.encode(decoded) == value &&
                decoded[0] == 0x30.toByte()) { "Invalid MASQUE key" }
        } finally {
            decoded.fill(0)
        }
    }

    fun validate(node: JSONObject) {
        if (!isMasque(node)) return
        require(!node.has("profile") && !flag(node, "system") && !flag(node, "use_l4_proxy")) {
            "MASQUE requires pre-enrolled CONNECT-IP credentials"
        }
        val credentials = node.optJSONObject("credentials")
            ?: throw IllegalArgumentException("Missing MASQUE credentials")
        require(credentials.keys().asSequence().all { it in setOf("private_key", "public_key", "ipv4", "ipv6") }) {
            "Unsupported MASQUE credential field"
        }
        key(credentials, "private_key")
        key(credentials, "public_key")
        require(credentials.has("ipv4") || credentials.has("ipv6")) { "Missing MASQUE interface address" }
        if (credentials.has("ipv4")) ip(text(credentials, "ipv4"), 4, true)
        if (credentials.has("ipv6")) ip(text(credentials, "ipv6"), 6, true)
        ip(text(node, "address"))
        requirePort(node, "port")
        val h2 = flag(node, "use_http2")
        val auto = flag(node, "auto_http2")
        if (auto) {
            require(!h2) { "Conflicting MASQUE transports" }
            ip(text(node, "http2_address"))
            requirePort(node, "http2_port")
        } else {
            require(!node.has("http2_address") && !node.has("http2_port")) {
                "Unexpected MASQUE fallback endpoint"
            }
        }
        if (node.has("tls")) {
            val tls = node.optJSONObject("tls")
                ?: throw IllegalArgumentException("Invalid MASQUE TLS options")
            require(!flag(tls, "insecure")) { "MASQUE requires peer key verification" }
        }
    }
}
