package com.niefigger.hub.config.routing

import java.net.InetAddress

/** Validate visual rule conditions before either saving or compiling them.
 * Never discard a malformed condition and compile a wider rule instead. */
internal object RouteConditionValidation {
    data class Ports(val values: List<Int>, val ranges: List<String>)
    data class Conditions(
        val domains: List<String>, val destinationIps: List<String>, val sourceIps: List<String>,
        val destinationPorts: Ports, val sourcePorts: Ports
    )

    private fun tokens(input: String, field: String): List<String> {
        if (input.isBlank()) return emptyList()
        return input.split(',', '\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }
            .also { require(it.isNotEmpty()) { "$field: specify a condition" } }
    }

    private fun portNumber(value: String, field: String): Int {
        require(value.matches(Regex("[0-9]{1,5}"))) { "$field: invalid port number" }
        return value.toInt().also { require(it in 0..65535) { "$field: port must be between 0 and 65535" } }
    }

    fun ports(input: String, field: String): Ports {
        val values = mutableListOf<Int>()
        val ranges = mutableListOf<String>()
        for (token in tokens(input, field)) {
            if (':' !in token) {
                values.add(portNumber(token, field))
                continue
            }
            val parts = token.split(':')
            require(parts.size == 2 && parts.any { it.isNotEmpty() }) { "$field: invalid port range" }
            val first = parts[0].takeIf { it.isNotEmpty() }?.let { portNumber(it, field) }
            val last = parts[1].takeIf { it.isNotEmpty() }?.let { portNumber(it, field) }
            require((first ?: 0) <= (last ?: 65535)) { "$field: reversed port range" }
            ranges.add("${first ?: ""}:${last ?: ""}")
        }
        return Ports(values.distinct(), ranges.distinct())
    }

    private fun selector(token: String, prefix: String, field: String): Boolean {
        if (!token.startsWith(prefix)) return false
        val code = token.removePrefix(prefix)
        require(code.matches(Regex("[A-Za-z0-9._!-]+"))) { "$field: invalid SRS selector" }
        return true
    }

    private fun literal(value: String, field: String) {
        val parts = value.split('/')
        require(parts.size in 1..2) { "$field: invalid IP/CIDR" }
        val host = parts[0]
        val ipv6 = ':' in host
        if (ipv6) {
            // Numeric syntax only: no DNS resolution and no scoped addresses.
            require(host.matches(Regex("[0-9a-fA-F:.]+")) &&
                runCatching { InetAddress.getByName(host) }.isSuccess) { "$field: invalid IPv6 address" }
        } else {
            val octets = host.split('.')
            require(octets.size == 4 && octets.all {
                it.matches(Regex("[0-9]{1,3}")) && it.toInt() in 0..255 &&
                    (it.length == 1 || !it.startsWith('0'))
            }) { "$field: invalid IPv4 address" }
        }
        if (parts.size == 2) {
            require(parts[1].matches(Regex("[0-9]{1,3}")) &&
                parts[1].toInt() in 0..(if (ipv6) 128 else 32)) { "$field: invalid IP prefix length" }
        }
    }

    fun ips(input: String, field: String, allowGeoIp: Boolean): List<String> =
        tokens(input, field).onEach {
            if (!allowGeoIp || !selector(it, "geoip:", field)) literal(it, field)
        }

    fun domains(input: String): List<String> = tokens(input, "Domain").onEach { token ->
        if (selector(token, "geosite:", "Domain")) return@onEach
        val prefix = token.substringBefore(':', "")
        val value = if (':' in token) {
            require(prefix in setOf("full", "domain", "regexp", "keyword")) { "Domain: unsupported condition prefix" }
            token.substringAfter(':')
        } else token
        require(value.isNotBlank()) { "Domain: empty condition" }
        // Regex syntax is validated by the actual core (Go RE2), not Java's
        // different regex dialect. Do not restrict keyword or regex literals.
        if (prefix !in setOf("regexp", "keyword")) {
            require(value.none { it.isWhitespace() || it.isISOControl() || it in "/\\\\:@?#*" }) {
                "Domain: enter a domain name or an explicit regexp/keyword condition"
            }
            val name = value.removePrefix(".").removeSuffix(".")
            require(name.isNotEmpty() && name.split('.').all { it.isNotEmpty() }) { "Domain: invalid domain name" }
        }
    }

    fun parse(domains: String, ip: String, source: String, port: String, sourcePort: String) = Conditions(
        domains(domains), ips(ip, "Destination IP", true), ips(source, "Source IP", false),
        ports(port, "Destination port"), ports(sourcePort, "Source port")
    )
}
