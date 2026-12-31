package com.niefigger.hub.config.wireguard

import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg
import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation
import com.niefigger.hub.config.wireguard.validation.ProtonAwgValidation
import java.util.Locale

internal object WarpConfExporter {
    enum class Variant(val number: Int) { QUIC(1), DOMAIN(2), SIP(3) }
    class Output(val fileName: String, val text: String, private val privateKey: String? = null,
                 private val protectedGraph: Boolean = false) {
        /** Redact only the exact generated private key. Copy/Save keep the original. */
        fun previewText(reveal: Boolean = false): String =
            if (protectedGraph && !reveal) "MASQUE Handshake Detour · <hidden>"
            else if (reveal || privateKey.isNullOrEmpty()) text else text
                .replace(privateKey, "<hidden>")
                // Android's JSONStringer escapes '/' inside Base64 values.
                .replace(privateKey.replace("/", "\\/"), "<hidden>")
    }
    data class Options(
        val endpoint: String,
        val dns: List<String>,
        val allowedIps: List<String>,
        val ipv6: Boolean = true,
        val mtu: Int = 1280,
        val keepalive: Int? = null,
        val noJunk: Boolean = false,
        val awg3: Map<String, String> = emptyMap(),
        val randomTrailers: Boolean = false,
        val disableCookies: Boolean = false,
        val junkOverrides: Map<String, String> = emptyMap(),
        val paddingHeaders: Map<String, String> = emptyMap(),
        val i: List<String> = List(5) { "" }
    )
    private fun single(value: String): String {
        require(value.isNotBlank() && value.none { it == '\r' || it == '\n' || it == '\u0000' })
        return value
    }
    private fun common(account: WarpAccount, o: Options, wireSock: Boolean = false): MutableList<String> {
        WarpConfigValidation.network(o.mtu, o.keepalive, o.ipv6)
        val addresses = listOf(account.ipv4.let { if ('/' in it) it else "$it/32" }) +
            if (o.ipv6) listOf(account.ipv6.let { if ('/' in it) it else "$it/128" }) else emptyList()
        val dns = o.dns.filter { o.ipv6 || ':' !in it }
        require(dns.isNotEmpty())
        return mutableListOf("[Interface]", "PrivateKey = ${single(account.privateKey)}",
            "Address = ${addresses.joinToString(", ", transform = ::single)}",
            "DNS = ${dns.joinToString(", ", transform = ::single)}", "MTU = ${o.mtu}").apply {
            if (!o.noJunk) WarpConfigValidation.junk(o.junkOverrides, wireSock = wireSock).forEach { (key, value) ->
                add("${key.replaceFirstChar { it.titlecase(Locale.ROOT) }} = $value")
            }
            if (!o.noJunk) ProtonAwgValidation.paddingHeaders(o.paddingHeaders).forEach { (key, value) ->
                add("${key.uppercase(Locale.ROOT)} = $value")
            }
        }
    }
    private fun peer(lines: MutableList<String>, account: WarpAccount, o: Options) {
        require(o.allowedIps.isNotEmpty())
        lines += listOf("", "[Peer]", "PublicKey = ${single(account.peerPublicKey)}",
            "AllowedIPs = ${o.allowedIps.joinToString(", ", transform = ::single)}",
            "Endpoint = ${single(o.endpoint)}")
        o.keepalive?.let { lines += "PersistentKeepalive = $it" }
    }
    fun awg(account: WarpAccount, o: Options, variant: Variant,
            number: Int, i1: String, i2: String? = null): Output {
        require(number in 10..99)
        val lines = common(account, o)
        val defaults = listOf(i1, i2.orEmpty())
        WarpConfigValidation.signatures(o.i).forEachIndexed { index, value ->
            val packet = value.ifBlank { defaults.getOrNull(index).orEmpty() }
            if (packet.isNotBlank()) lines += "I${index + 1} = ${single(packet)}"
        }
        for ((key, value) in WarpConfigValidation.ranges(o.awg3)) {
            lines += "$key = $value"
        }
        if (o.randomTrailers) lines += "RandomTrailers = on"
        if (o.disableCookies) lines += "DisableCookies = on"
        peer(lines, account, o)
        return Output("WARPv${variant.number}_$number.conf", lines.joinToString("\n", postfix = "\n"), account.privateKey)
    }
    /** NF Core dialect: no baked-in I1 or I2, retain explicitly chosen I2–I5. */
    fun nativeAwg(account: WarpAccount, o: Options, profile: ProtonNativeAwg.Profile,
                  number: Int, domain: String): Output {
        require(number in 10..99)
        val signatures = WarpConfigValidation.signatures(o.i)
        require(signatures.first().isEmpty()) { "Native I1 conflicts with manual I1" }
        val options = org.json.JSONObject()
        ProtonNativeAwg.applyGenerated(options, profile, domain)
        val lines = common(account, o)
        lines += "Ip = ${options.getString("ip")}"
        if (options.has("id")) lines += "Id = ${single(options.getString("id"))}"
        if (options.has("ib")) lines += "Ib = ${options.getString("ib")}"
        signatures.forEachIndexed { index, value ->
            if (value.isNotBlank()) lines += "I${index + 1} = ${single(value)}"
        }
        for ((key, value) in WarpConfigValidation.ranges(o.awg3)) lines += "$key = $value"
        // Match the Hub INI reader's boolean syntax, without changing legacy output.
        if (o.randomTrailers) lines += "RandomTrailers = true"
        if (o.disableCookies) lines += "DisableCookies = true"
        peer(lines, account, o)
        return Output("WARP-NF-${profile.name.lowercase(Locale.ROOT)}_$number.conf",
            lines.joinToString("\n", postfix = "\n"), account.privateKey)
    }

    fun wireSock(account: WarpAccount, o: Options, number: Int,
                 domain: String, ip: String, ib: String): Output {
        require(number in 10..99)
        val lines = common(account, o, wireSock = true)
        lines += listOf("", "# Protocol masking", "Id = ${single(domain)}",
            "Ip = ${single(ip)}", "Ib = ${single(ib)}")
        peer(lines, account, o)
        return Output("WARPw_$number.conf", lines.joinToString("\n", postfix = "\n"), account.privateKey)
    }
}
