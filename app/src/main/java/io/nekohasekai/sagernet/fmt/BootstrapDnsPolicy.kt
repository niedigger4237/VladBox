package io.nekohasekai.sagernet.fmt

import java.util.Locale
import moe.matsuri.nb4a.SingBoxOptions.DNSServerOptions

/** Bootstrap must be independently dialable: only literal IP endpoints, no DNS
 * dependency, no proxy detour, no insecure TLS option. */
internal object BootstrapDnsPolicy {
    data class Server(val type: String, val host: String, val port: Int? = null,
        val path: String? = null, val tlsName: String? = null)

    private val providers = mapOf(
        "cloudflare" to ("1.1.1.1" to "cloudflare-dns.com"),
        "quad9" to ("9.9.9.9" to "dns.quad9.net"),
        "google" to ("8.8.8.8" to "dns.google")
    )

    fun select(preset: String, custom: String, tlsName: String): Server? {
        if (preset == "system") return null
        if (preset == "custom") return parse(custom, tlsName)
        val provider = providers[preset.substringBefore('_')] ?: error("Unknown Bootstrap DNS preset")
        return when (preset.substringAfter('_', "udp")) {
            "udp" -> Server("udp", provider.first)
            "doh" -> Server("https", provider.first, tlsName = provider.second)
            "dot" -> Server("tls", provider.first, tlsName = provider.second)
            else -> error("Unknown Bootstrap DNS transport")
        }
    }

    fun validTlsName(raw: String): Boolean {
        val name = raw.trim()
        return name.isEmpty() || name.length <= 253 && name.split('.').all {
            it.length in 1..63 && it.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"))
        }
    }

    fun parse(address: String, tlsName: String): Server {
        // Retain the documented Bootstrap transport set. The common parser
        // validates syntax, ports and numeric IPs without a DNS lookup.
        val scheme = address.trim().substringBefore("://", "udp").lowercase(Locale.ROOT)
        require(scheme in setOf("udp", "tcp", "tls", "https")) { "Unsupported Bootstrap DNS transport" }
        val parsed = DnsServerAddress.parse(address)
        require(parsed.literal && parsed.host != null) { "Bootstrap DNS requires a literal IPv4 or IPv6 address" }
        require(validTlsName(tlsName)) { "Invalid Bootstrap DNS TLS server name" }
        val name = tlsName.trim().takeIf { it.isNotEmpty() && parsed.type in setOf("tls", "https") }
        return Server(parsed.type, parsed.host, parsed.port, parsed.path, name)
    }

    fun options(bootstrap: Server): DNSServerOptions = DNSServerOptions().apply {
        tag = "dns-bootstrap"
        type = bootstrap.type
        server = bootstrap.host
        server_port = bootstrap.port
        path = bootstrap.path
        if (bootstrap.tlsName != null) {
            _hack_config_map["tls"] = mapOf("enabled" to true, "server_name" to bootstrap.tlsName)
        }
    }
}
