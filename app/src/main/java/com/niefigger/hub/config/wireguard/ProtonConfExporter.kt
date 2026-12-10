package com.niefigger.hub.config.wireguard

import com.niefigger.hub.config.wireguard.validation.ProtonAwgValidation
import com.niefigger.hub.config.wireguard.proton.ProtonNetwork
import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation
import com.niefigger.hub.config.wireguard.validation.AwgJunkValidation

internal object ProtonConfExporter {
    enum class Format { AWG, WIRESOCK, CLASH, XRAY }
    enum class Junk { LIGHT, HEAVY, CUSTOM }
    data class Options(
        val format: Format = Format.AWG,
        // null means preserve the source value. MTU falls back to 1420
        // when the original file does not specify one.
        val port: Int? = null,
        val mtu: Int? = null,
        val keepalive: Int? = null,
        val junk: Junk = Junk.LIGHT,
        val jc: Int = 128,
        val jmin: Int = 1279,
        val jmax: Int = 1280,
        val noJunk: Boolean = false,
        val i: List<String> = List(5) { "" },
        val defaultI1: String = "",
        val wsDomain: String = "apteka.ru",
        val wsIp: String = "QUIC",
        val wsBrowser: String = "Chrome",
        val awg3: Boolean = false,
        val awg31: Boolean = false,
        val ranges: Map<String, String> = emptyMap(),
        val excludeLan: Boolean = false,
        val paddingHeaders: Map<String, String> = emptyMap()
    )
    data class Output(val fileName: String, val text: String) {
        override fun toString() = "Output(redacted)"
    }
    val ports = listOf(80, 88, 443, 500, 1194, 1224, 4500, 4569, 5060, 51820)
    val rangeKeys = listOf("ContentPaddingAddition", "RekeyAfterTime", "RekeyTimeout",
        "RejectAfterTime", "KeepaliveTimeout", "MaxHandshakeAttempts")

    internal fun single(value: String): String {
        require(value.isNotBlank() && value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "Invalid configuration value" }
        return value
    }
    internal fun validate(o: Options) {
        require(o.port == null || o.port in 1..65535) { "Invalid endpoint port" }
        require(o.mtu == null || o.mtu in 576..65535) { "Invalid MTU" }
        require(o.keepalive == null || o.keepalive in 0..65535)
        if (!o.noJunk) junkValues(o)
        require(o.i.size == 5)
        if (o.awg3 && o.format != Format.XRAY) WarpConfigValidation.ranges(o.ranges)
    }
    private fun junkValues(o: Options): Triple<Int, Int, Int> =
        when (o.junk) {
            Junk.LIGHT -> Triple(3, 1, 3)
            Junk.HEAVY -> Triple(30, 10, 30)
            Junk.CUSTOM -> Triple(o.jc, o.jmin, o.jmax)
        }.also { (jc, min, max) ->
            AwgJunkValidation.validate(jc, min, max, o.format == Format.WIRESOCK)
        }

    internal fun awg(p: ProtonParser.Config, o: Options): Map<String, String> {
        val result = linkedMapOf<String, String>()
        if (!o.noJunk) {
            val (jc, min, max) = junkValues(o)
            result["jc"] = jc.toString()
            result["jmin"] = min.toString()
            result["jmax"] = max.toString()
        }
        // Junk and signature packets are client-side choices; padding/header
        // settings must match the server; preserve source unless explicitly overridden.
        require(p.awg["headerprotectionkey"].isNullOrBlank()) {
            "Source HeaderProtectionKey is not supported by this converter"
        }
        require(p.awg["randomtrailers"].isNullOrBlank() ||
            p.awg["randomtrailers"]?.lowercase(java.util.Locale.ROOT) in listOf("off", "false", "0")) {
            "Source RandomTrailers requires matching server support and cannot be converted"
        }
        // AWG 1.0 editor mode explicitly omits J/S/H fields. Xray still
        // rejects incompatible source headers, regardless of the toggle.
        if (!o.noJunk || o.format == Format.XRAY) {
            result.putAll(ProtonAwgValidation.paddingHeaders(
                if (o.format == Format.XRAY) emptyMap() else o.paddingHeaders, p.awg))
        }
        if (o.format == Format.XRAY) {
            require((1..4).all { result["s$it"] == "0" && result["h$it"] == it.toString() }) {
                "Xray cannot preserve custom AmneziaWG padding or headers"
            }
        }
        return result
    }
    internal fun port(p: ProtonParser.Config, o: Options): Int = o.port ?: p.port
    internal fun mtu(p: ProtonParser.Config, o: Options): Int =
        (o.mtu ?: p.mtu ?: 1420).also {
            WarpConfigValidation.network(it, keepalive(p, o), p.addresses.any { address -> ':' in address })
        }
    internal fun keepalive(p: ProtonParser.Config, o: Options): Int? = o.keepalive ?: p.keepalive

    internal fun endpoint(p: ProtonParser.Config, o: Options): String =
        (if (':' in p.host) "[${single(p.host)}]" else single(p.host)) + ":" + port(p, o)

    internal fun signatures(p: ProtonParser.Config, o: Options): List<String> =
        o.i.mapIndexed { n, value ->
            val chosen = value.ifBlank { p.awg["i${n + 1}"].orEmpty() }
                .ifBlank { if (n == 0) o.defaultI1 else "" }
            if (chosen.isBlank()) "" else ProtonAwgValidation.signature(chosen, "I${n + 1}")
        }.also { require(it.first().isNotBlank()) { "Missing I1 signature" } }

    internal fun xrayI1(p: ProtonParser.Config, o: Options): String {
        val value = o.i.first().ifBlank { p.awg["i1"].orEmpty() }.ifBlank { o.defaultI1 }
        require((2..5).all { p.awg["i$it"].isNullOrBlank() }) {
            "Xray cannot preserve source I2-I5 signatures"
        }
        return ProtonAwgValidation.staticHex(value)
    }

    fun export(p: ProtonParser.Config, o: Options, index: Int = 0): Output =
        exportWithRoutes(p, o, index, ProtonNetwork::excludeLan)

    internal fun exportWithRoutes(p: ProtonParser.Config, o: Options, index: Int,
                                  resolveRoutes: (List<String>, List<String>) -> List<String>): Output {
        validate(o)
        require(o.format == Format.AWG || o.format == Format.WIRESOCK)
        val a = awg(p, o)
        val lines = mutableListOf("# ${single(p.name)}", "[Interface]",
            "PrivateKey = ${single(p.privateKey)}",
            "Address = ${p.addresses.joinToString(", ", transform = ::single)}")
        if (p.dns.isNotEmpty()) lines += "DNS = ${p.dns.joinToString(", ", transform = ::single)}"
        lines += "MTU = ${mtu(p, o)}"
        listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4").zip(
            listOf("Jc", "Jmin", "Jmax", "S1", "S2", "S3", "S4", "H1", "H2", "H3", "H4")).forEach { (key, label) ->
            a[key]?.let { lines += "$label = $it" }
        }
        if (o.format == Format.AWG) {
            signatures(p, o).forEachIndexed { n, value ->
                if (value.isNotBlank()) lines += "I${n + 1} = $value"
            }
        } else {
            lines += listOf("Id = ${single(o.wsDomain)}", "Ip = ${single(o.wsIp)}", "Ib = ${single(o.wsBrowser)}")
        }
        if (o.awg3) WarpConfigValidation.ranges(o.ranges).forEach { (key, value) ->
            lines += "$key = $value"
        }
        if (o.awg31) lines += "DisableCookies = on"
        lines += listOf("", "[Peer]", "PublicKey = ${single(p.publicKey)}")
        p.presharedKey?.let { lines += "PresharedKey = ${single(it)}" }
        val allowed = if (o.excludeLan) resolveRoutes(p.allowedIps, p.dns) else p.allowedIps
        require(allowed.isNotEmpty()) { "No AllowedIPs remain after excluding LAN" }
        lines += "AllowedIPs = ${allowed.joinToString(", ", transform = ::single)}"
        lines += "Endpoint = ${endpoint(p, o)}"
        keepalive(p, o)?.let { lines += "PersistentKeepalive = $it" }
        return Output(fileName(p, index, "conf"), lines.joinToString("\n", postfix = "\n"))
    }

    internal fun fileName(p: ProtonParser.Config, index: Int, ext: String): String {
        val raw = p.name.replace("-FREE", "").replace(Regex("[^a-zA-Z0-9]+"), "_")
            .trim('_').take(120).trimEnd('_').ifEmpty { "config_${index + 1}" }
        // Windows reserves these basenames even when an extension is present.
        val reserved = Regex("(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])")
        val base = if (reserved.matches(raw)) "config_$raw" else raw
        return "$base.$ext"
    }
}
