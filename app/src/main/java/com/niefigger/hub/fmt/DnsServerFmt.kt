package com.niefigger.hub.fmt

import com.niefigger.hub.config.routing.RouteConditionValidation
import com.niefigger.hub.config.dns.BootstrapDnsPolicy
import com.niefigger.hub.config.dns.DnsRoutingPolicy
import java.net.IDN
import java.util.Locale
import com.niefigger.hub.SingBoxOptions.DNSServerOptions
import com.niefigger.hub.SingBoxOptions.DNSOptions

/** Managed DNS uses typed sing-box transports. */
internal object DnsServerAddress {
    data class Parsed(val type: String, val host: String? = null, val port: Int? = null,
        val path: String? = null, val interfaceName: String? = null, val literal: Boolean = false)

    internal fun literalIp(host: String): Boolean =
        host.isNotBlank() && '/' !in host && runCatching {
            RouteConditionValidation.ips(host, "DNS server", false) == listOf(host)
        }.getOrDefault(false)

    fun parse(address: String): Parsed {
        val raw = address.trim()
        require(raw.isNotEmpty() && raw.none { it.isWhitespace() || it.isISOControl() ||
            it in "@#?\\\\" }) { "Invalid DNS address (credentials, query and fragment are unsupported)" }
        if (raw.equals("local", ignoreCase = true)) return Parsed("local")
        val scheme = raw.substringBefore("://", "udp").lowercase(Locale.ROOT)
        val rest = raw.substringAfter("://", raw)
        if (scheme == "dhcp") {
            require(rest.isEmpty() || rest == "auto" || rest.matches(Regex("[A-Za-z0-9_.-]+"))) {
                "Invalid DHCP DNS interface"
            }
            return Parsed("dhcp", interfaceName = rest.takeIf { it.isNotEmpty() && it != "auto" })
        }
        val type = when (scheme) {
            "udp", "tcp", "tls", "https", "quic", "h3" -> scheme
            "http3" -> "h3"
            "dot" -> "tls"
            "doh" -> "https"
            "doq" -> "quic"
            else -> throw IllegalArgumentException("Unsupported DNS transport")
        }
        val authority = rest.substringBefore('/')
        val path = if ('/' in rest) "/" + rest.substringAfter('/') else null
        require(path == null || type == "https" || type == "h3") { "Only DoH and HTTP/3 DNS support a path" }
        val host: String
        val portText: String?
        if (authority.startsWith('[')) {
            val match = Regex("^\\[([^]]+)\\](?::([0-9]+))?$").matchEntire(authority)
                ?: throw IllegalArgumentException("Invalid bracketed DNS address")
            host = match.groupValues[1]
            require(':' in host && literalIp(host)) { "DNS brackets require a valid IPv6 address" }
            portText = match.groups[2]?.value
        } else if (authority.count { it == ':' } == 1) {
            host = authority.substringBefore(':')
            portText = authority.substringAfter(':')
        } else {
            host = authority
            portText = null
        }
        val literal = literalIp(host)
        val normalized = if (literal) host else {
            require(host.isNotBlank() && ':' !in host && '[' !in host && ']' !in host &&
                !host.all { it.isDigit() || it == '.' }) { "Invalid DNS server host" }
            val ascii = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES)
            require(ascii.removeSuffix(".").isNotEmpty() && ascii.length <= 254) { "Invalid DNS server host" }
            ascii
        }
        val port = portText?.let {
            require(it.matches(Regex("[0-9]{1,5}"))) { "Invalid DNS server port" }
            it.toInt().also { value -> require(value in 1..65535) { "Invalid DNS server port" } }
        }
        return Parsed(type, normalized, port, path?.takeUnless { it == "/dns-query" }, literal = literal)
    }
}

/** Resolve hostname transports with the designated bootstrap resolver; numeric
 * hosts, local and DHCP must not acquire a spurious resolver dependency. */
fun buildDnsServer(address: String, tag: String, resolver: String?): DNSServerOptions {
    return buildDnsServer(DnsServerAddress.parse(address), tag, resolver)
}

internal fun buildDnsServer(parsed: DnsServerAddress.Parsed, tag: String, resolver: String?): DNSServerOptions =
    DNSServerOptions().apply {
        this.tag = tag
        type = parsed.type
        server = parsed.host
        server_port = parsed.port
        path = parsed.path
        interface_ = parsed.interfaceName
        if (parsed.host != null && !parsed.literal) domain_resolver = resolver
    }

/** Append typed Modern DNS servers in dependency order; no settings or network reads. */
internal fun appendManagedDnsServers(
    dns: DNSOptions, dnsServers: DnsRoutingPolicy.Servers, bootstrap: BootstrapDnsPolicy.Server?,
) {
    // ---- DNS servers: sing-box >= 1.12 format (legacy format removed in 1.14) ----
    dns.servers.add(DNSServerOptions().apply {
        type = "local"
        tag = "dns-local"
    })

    if (bootstrap != null) dns.servers.add(BootstrapDnsPolicy.options(bootstrap))
    dns.servers.add(buildDnsServer(
        dnsServers.direct, "dns-direct",
        if (bootstrap == null) "dns-local" else "dns-bootstrap"
    ))

    // Direct Only and URL tests have no managed Remote DNS server.
    dnsServers.remote?.let { remote ->
        dns.servers.add(buildDnsServer(remote, "dns-remote", "dns-direct").apply {
            detour = TAG_PROXY
        })
    }
}
