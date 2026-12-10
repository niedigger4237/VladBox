package com.niefigger.hub.config.wireguard.validation

import okhttp3.HttpUrl
import com.niefigger.hub.config.wireguard.validation.AwgJunkValidation
import com.niefigger.hub.config.wireguard.validation.ProtonAwgValidation
import java.net.IDN

/** Local validation only: no DNS or Cloudflare requests. */
internal object WarpConfigValidation {
    val rangeKeys = listOf("ContentPaddingAddition", "RekeyAfterTime",
        "RekeyTimeout", "RejectAfterTime", "KeepaliveTimeout", "MaxHandshakeAttempts")

    fun network(mtu: Int, keepalive: Int?, ipv6: Boolean) {
        val minimum = if (ipv6) 1280 else 576
        require(mtu in minimum..65535) { "MTU must be between $minimum and 65535" }
        require(keepalive == null || keepalive in 0..65535) { "Keepalive must be between 0 and 65535 seconds" }
    }

    val junkKeys = listOf("jc", "jmin", "jmax")

    fun junk(overrides: Map<String, String>, xray: Boolean = false, wireSock: Boolean = false): Map<String, String> {
        require(overrides.keys.all { it in junkKeys }) { "Unknown junk field" }
        val defaults = if (xray) listOf(8, 23, 911) else listOf(4, 40, 70)
        val values = junkKeys.mapIndexed { i, key ->
            val raw = overrides[key]?.trim().orEmpty()
            if (raw.isEmpty()) defaults[i] else {
                require(raw.matches(Regex("[0-9]{1,5}"))) { "Invalid $key" }
                raw.toInt()
            }
        }
        AwgJunkValidation.validate(values[0], values[1], values[2], wireSock)
        return junkKeys.zip(values.map { it.toString() }).toMap()
    }

    fun signatures(values: List<String>, xray: Boolean = false): List<String> {
        require(values.size == 5) { "Expected five signature fields" }
        return values.mapIndexed { i, value ->
            if (value.isBlank() || (xray && i > 0)) ""
            else if (xray) ProtonAwgValidation.staticHex(value)
            else ProtonAwgValidation.signature(value, "I${i + 1}")
        }
    }

    fun domain(value: String): String {
        val host = try {
            IDN.toASCII(value.trim(), IDN.USE_STD3_ASCII_RULES)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid domain name")
        }
        require(host.length in 1..253 && host.split('.').all { it.length in 1..63 }) {
            "Invalid domain name"
        }
        return host
    }

    fun endpoint(value: String): String {
        val address = value.trim()
        require(address.none { it.isWhitespace() || it.isISOControl() }) { "Invalid endpoint" }
        val host: String
        val portText: String
        if (address.startsWith("[")) {
            val end = address.indexOf(']')
            require(end > 1 && address.getOrNull(end + 1) == ':') { "Use [IPv6]:port for IPv6 endpoints" }
            host = address.substring(1, end)
            portText = address.substring(end + 2)
            require(':' in host && host.all { it in "0123456789abcdefABCDEF:." }) { "Invalid IPv6 endpoint" }
            try {
                HttpUrl.Builder().scheme("https").host(host).build()
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid IPv6 endpoint")
            }
        } else {
            require(address.count { it == ':' } == 1) { "Endpoint must contain a host and port" }
            host = address.substringBeforeLast(':')
            portText = address.substringAfterLast(':')
            if (host.all { it in '0'..'9' || it == '.' }) {
                val octets = host.split('.')
                require(octets.size == 4 && octets.all {
                    it.matches(Regex("0|[1-9][0-9]{0,2}")) && it.toInt() in 0..255
                }) { "Invalid IPv4 endpoint" }
            } else domain(host)
        }
        require(portText.matches(Regex("[0-9]{1,5}")) && portText.toInt() in 1..65535) {
            "Endpoint port must be between 1 and 65535"
        }
        return if (address.startsWith("[")) "[$host]:${portText.toInt()}" else "${domain(host)}:${portText.toInt()}"
    }

    /** AWG 3+ fields are unsigned 32-bit scalars/ranges. Preserve the
     * application's empty/zero = omitted convention. */
    fun ranges(values: Map<String, String>): Map<String, String> {
        require(values.keys.all { it in rangeKeys }) { "Unknown AWG parameter" }
        val result = linkedMapOf<String, String>()
        for (key in rangeKeys) {
            val raw = values[key]?.trim().orEmpty()
            if (raw.isEmpty()) continue
            val parts = raw.split('-')
            require(parts.size in 1..2 && parts.all { it.matches(Regex("[0-9]{1,10}")) }) {
                "$key must be an unsigned number or min-max range"
            }
            val numbers = parts.map { it.toLong() }
            require(numbers.all { it in 0L..4294967295L } && numbers.first() <= numbers.last()) {
                "$key must be an ordered uint32 range"
            }
            if (numbers.all { it == 0L }) continue
            result[key] = numbers.joinToString("-")
        }
        return result
    }
}
