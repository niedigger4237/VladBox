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

    /** Accept the reviewed LxBox Cloudflare subset without changing the
     * native NF Core schema. Reject mixed dialects and unmapped options. */
    fun normalize(node: JSONObject): JSONObject {
        if (!isMasque(node)) return node
        val lx = node.has("server") || node.has("server_port") || node.has("vhttp") ||
            node.has("private_key") || node.has("public_key") || node.opt("profile") is String
        if (!lx) {
            validate(node)
            return node
        }
        val allowed = setOf("type", "tag", "name", "remarks", "ps", "server",
            "server_port", "profile", "vhttp", "private_key", "public_key",
            "ip", "ipv6", "tls", "mtu", "keep_alive_period", "detour")
        require(node.keys().asSequence().all { it in allowed }) {
            "Unsupported or mixed LxBox MASQUE fields"
        }
        if (node.has("profile")) require(node.opt("profile") == "cloudflare") {
            "Only the LxBox Cloudflare MASQUE profile is supported"
        }
        if (node.has("mtu")) require(node.opt("mtu") is Number &&
            (node.opt("mtu") as Number).toDouble() == 1280.0) {
            "NF Core MASQUE currently requires MTU 1280"
        }
        val mode = if (node.has("vhttp")) text(node, "vhttp") else "auto"
        require(mode in setOf("h2", "h3", "auto")) { "Unsupported LxBox MASQUE HTTP version" }
        val endpoint = text(node, "server")
        requirePort(node, "server_port")
        val port = node.getInt("server_port")
        val credentials = JSONObject().put("private_key", text(node, "private_key"))
            .put("public_key", text(node, "public_key"))
        if (node.has("ip")) credentials.put("ipv4", text(node, "ip"))
        if (node.has("ipv6")) credentials.put("ipv6", text(node, "ipv6"))
        val tls = if (node.has("tls")) {
            JSONObject((node.optJSONObject("tls")
                ?: throw IllegalArgumentException("Invalid LxBox MASQUE TLS options")).toString())
        } else JSONObject()
        require(tls.keys().asSequence().all { it in setOf("server_name", "insecure",
            "cipher_suites", "curve_preferences", "fragment", "record_fragment", "fragment_fallback_delay") }) {
            "Unsupported LxBox MASQUE TLS field"
        }
        if (tls.has("server_name")) text(tls, "server_name")
        require(!flag(tls, "insecure")) { "MASQUE requires peer key verification" }
        val converted = JSONObject().put("type", "masque").put("system", false)
            .put("address", endpoint).put("port", port).put("credentials", credentials)
            .put("use_http2", mode == "h2").put("tls", tls)
        if (mode == "auto") converted.put("auto_http2", true)
            .put("http2_address", endpoint).put("http2_port", port)
        for (field in listOf("tag", "name", "remarks", "ps", "detour")) {
            if (node.has(field)) converted.put(field, text(node, field))
        }
        if (node.has("keep_alive_period")) converted.put("udp_keepalive_period", text(node, "keep_alive_period"))
        validate(converted)
        return converted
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
