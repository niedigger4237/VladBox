package com.niefigger.hub.config.wireguard.proton

import java.math.BigInteger

/** Numeric IP parsing and route subtraction without DNS lookups. */
internal object ProtonNetwork {
    private val ipv4Part = Regex("0|[1-9][0-9]{0,2}")
    private val ipv6Part = Regex("[0-9a-fA-F]{1,4}")
    private val prefixLength = Regex("[0-9]{1,3}")

    internal class RouteMemo(private val compute: (List<String>, List<String>) -> List<String> = ProtonNetwork::excludeLan) {
        private var previous: Pair<List<String>, List<String>>? = null
        private var result: List<String> = emptyList()

        fun resolve(routes: List<String>, dns: List<String>): List<String> {
            val key = routes to dns
            if (previous != key) {
                result = compute(routes, dns)
                previous = key
            }
            return result
        }
    }

    private data class Ip(val bits: Int, val number: BigInteger)
    private data class Prefix(val bits: Int, val number: BigInteger, val length: Int) {
        fun contains(other: Prefix): Boolean = bits == other.bits && length <= other.length &&
            number == mask(other.number, bits, length)

        fun children(): List<Prefix> {
            val next = length + 1
            return listOf(Prefix(bits, number, next),
                Prefix(bits, number.setBit(bits - next), next))
        }

        fun text(): String {
            val host = if (bits == 32) (3 downTo 0).joinToString(".") {
                number.shiftRight(it * 8).and(BigInteger.valueOf(255)).toString()
            } else (7 downTo 0).joinToString(":") {
                number.shiftRight(it * 16).and(BigInteger.valueOf(65535)).toString(16)
            }
            return "$host/$length"
        }
    }

    private fun mask(number: BigInteger, bits: Int, length: Int): BigInteger =
        number.shiftRight(bits - length).shiftLeft(bits - length)

    private fun ip(value: String, field: String): Ip {
        fun fail(): Nothing = throw IllegalArgumentException("Invalid $field IP address")
        if (':' !in value) {
            val parts = value.split('.')
            if (parts.size != 4 || parts.any {
                !it.matches(ipv4Part) || it.toInt() !in 0..255
            }) fail()
            return Ip(32, parts.fold(BigInteger.ZERO) { a, b -> a.shiftLeft(8).or(BigInteger.valueOf(b.toLong())) })
        }
        // Native IPv6 only; no hostnames, zone IDs or mapped IPv4 literals.
        val compressed = "::" in value
        val halves = if (compressed) value.split("::") else listOf(value)
        if (halves.size != (if (compressed) 2 else 1)) fail()
        val groups = halves.map { if (it.isEmpty()) emptyList() else it.split(':') }
        val explicit = groups.flatten()
        if (explicit.any { !it.matches(ipv6Part) } ||
            (if (compressed) explicit.size >= 8 else explicit.size != 8)) fail()
        val words = if (compressed) groups[0] + List(8 - explicit.size) { "0" } + groups[1] else explicit
        val number = words.fold(BigInteger.ZERO) { a, b -> a.shiftLeft(16).or(BigInteger.valueOf(b.toLong(16))) }
        if (number.shiftRight(32) == BigInteger.valueOf(65535)) fail()
        return Ip(128, number)
    }

    private fun prefix(value: String, field: String): Prefix {
        val parts = value.split('/')
        require(parts.size in 1..2) { "Invalid $field prefix" }
        val ip = ip(parts[0], field)
        val length = if (parts.size == 1) ip.bits else {
            require(parts[1].matches(prefixLength)) { "Invalid $field prefix" }
            parts[1].toInt()
        }
        require(length in 0..ip.bits) { "Invalid $field prefix" }
        return Prefix(ip.bits, mask(ip.number, ip.bits, length), length)
    }

    fun address(value: String): String {
        val parsed = prefix(value, "Address")
        // Interface addresses keep their host bits, unlike route prefixes.
        return if ('/' in value) value else "$value/${parsed.length}"
    }

    fun route(value: String): String {
        val parsed = prefix(value, "AllowedIPs")
        return if ('/' in value) value else "$value/${parsed.length}"
    }

    fun dns(value: String): String {
        ip(value, "DNS")
        return value
    }

    private val local = listOf("0.0.0.0/8", "10.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16",
        "172.16.0.0/12", "192.168.0.0/16", "::/128", "::1/128", "fc00::/7", "fe80::/10")
        .map { prefix(it, "local route") }

    private fun subtract(route: Prefix, exclusion: Prefix): List<Prefix> = when {
        exclusion.contains(route) -> emptyList()
        !route.contains(exclusion) -> listOf(route)
        else -> route.children().flatMap { subtract(it, exclusion) }
    }

    fun excludeLan(original: List<String>, dns: List<String>): List<String> {
        val routes = original.map { prefix(it, "AllowedIPs") }
        val remaining = routes.flatMap { route ->
            local.fold(listOf(route)) { current, exclusion -> current.flatMap { subtract(it, exclusion) } }
        }.toMutableList()
        // Proton's private DNS must remain reachable through the tunnel, but
        // never add a DNS route outside the original AllowedIPs.
        for (server in dns) {
            val parsed = ip(server, "DNS")
            val host = Prefix(parsed.bits, parsed.number, parsed.bits)
            if (routes.any { it.contains(host) } && remaining.none { it.contains(host) }) remaining += host
        }
        return remaining.distinct().map { it.text() }
    }
}
