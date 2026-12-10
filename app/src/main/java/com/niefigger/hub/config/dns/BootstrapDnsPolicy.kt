package com.niefigger.hub.config.dns

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.DnsServerAddress
import java.util.Locale
import com.niefigger.hub.SingBoxOptions.DNSServerOptions
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.util.network.isIpAddress
import com.niefigger.hub.utils.JavaUtil.gson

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

    /** Keep the existing strategy gate for previous chain hops. */
    fun appendPreviousHopDomain(
        domainListDNSDirectForce: MutableList<String>, previousBean: AbstractBean?, defaultServerDomainStrategy: String,
    ) {
        previousBean?.apply {
            // don't loopback
            if (defaultServerDomainStrategy != "" && !serverAddress.isIpAddress()) {
                domainListDNSDirectForce.add("full:$serverAddress")
            }
        }
    }

    /** Collect physical ingress and active Remote hostnames before server assembly. */
    fun appendIngressDomains(
        domainListDNSDirectForce: MutableList<String>, bypassDNSBeans: Set<AbstractBean>, dnsServers: DnsRoutingPolicy.Servers,
    ) {
        // Bypass Lookup for the first profile
        bypassDNSBeans.forEach {
            var serverAddr = it.serverAddress

            if (it is ConfigBean) {
                var config = mutableMapOf<String, Any>()
                config = gson.fromJson(it.config, config.javaClass)
                config["server"]?.apply {
                    serverAddr = toString()
                }
            }

            if (!serverAddr.isIpAddress()) {
                domainListDNSDirectForce.add("full:${serverAddr}")
            }
        }

        // Only the configured Remote transport needs its hostname resolved
        // through Direct DNS. Unused lines must never alter query routing.
        dnsServers.remoteHostname?.let { domainListDNSDirectForce.add("full:$it") }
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
