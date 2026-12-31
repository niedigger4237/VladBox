package com.niefigger.hub.generator.warp

import com.niefigger.hub.generator.warp.MasqueExporter.Http
import com.niefigger.hub.generator.warp.MasqueExporter.Format
import org.json.JSONObject
import java.util.Locale
import kotlin.random.Random

internal enum class MasqueMode { MANUAL, ADAPTIVE, EXHAUSTIVE, RANDOM;
    val active get() = this == ADAPTIVE || this == EXHAUSTIVE
}
internal enum class SniMode { DEFAULT, RANDOM, CUSTOM }
internal enum class MasqueRegion { AUTO, GLOBAL, RU, BY, KZ, CN, IR, TR, CUSTOM }

internal data class MasqueOptions(
    val mode: MasqueMode = MasqueMode.MANUAL,
    val sniMode: SniMode = SniMode.DEFAULT,
    val region: MasqueRegion = MasqueRegion.AUTO,
    val names: String? = null,
    val extraH2: String = "",
    val extraH3: String = "",
    val tcp: String = "",
    val udp: String = "",
    val automatic: Boolean = true,
    val reuse: Boolean = true,
    val budget: Int = 15,
    // Untouched editors keep the historical mixed search. An explicit
    // H2/H3 selection must never be satisfied by the other transport.
    val onlySelectedHttp: Boolean = false
) {
    override fun toString() = "MasqueOptions($mode)"
}

internal data class MasqueEdge(val ip: String, val port: Int) {
    init {
        require('/' !in ip && ip.trim() == ip && !ip.startsWith("169.254."))
        WarpAccountValidation.ipv4(ip)
        require(port in 1..65535)
    }
    fun checkTcp() = require(ip !in setOf("162.159.198.1", "162.159.199.1")) { "H3-only endpoint" }
    override fun toString() = "$ip:$port"

    companion object {
        fun port(raw: String): Int {
            require(raw.matches(Regex("[0-9]{1,5}")))
            return raw.toInt().also { require(it in 1..65535) }
        }
        fun parse(raw: String): MasqueEdge {
            require(':' in raw)
            return MasqueEdge(raw.substringBefore(':'), port(raw.substringAfter(':')))
        }
    }
}

internal data class MasqueChoice(
    val format: Format, val http: Http, val address: MasqueEdge,
    val fallback: MasqueEdge?, val sni: String
) {
    fun settings(): MasqueExporter.Settings {
        val tcp = fallback ?: address
        return MasqueExporter.Settings(format, http, tcp.ip, tcp.port.toString(), sni,
            if (format == Format.NF_CORE && http == Http.H2) "" else address.toString())
    }
    fun label() = "$http · $address" + (fallback?.let { " → $it" } ?: "") + " · $sni"
}

internal data class MasqueCandidate(val choice: MasqueChoice, val source: String)

internal class MasquePool(raw: String) {
    private val data = JSONObject(raw.also { require(it.length in 1..32768) })
    private fun strings(key: String, allowEmpty: Boolean = false, obj: JSONObject = data): List<String> {
        val array = obj.getJSONArray(key)
        require(array.length() <= 32 && (allowEmpty || array.length() > 0))
        return List(array.length()) { array.get(it) as String }.distinct()
    }
    private fun ports(key: String): List<Int> {
        val values = data.getJSONArray(key)
        require(values.length() in 1..16)
        return List(values.length()) {
            (values.get(it) as Int).also { port -> require(port in 1..65535) }
        }.distinct()
    }
    private val shared = strings("shared")
    private val tcpOnly = strings("h2", true)
    private val udpOnly = strings("h3")
    private val excluded = strings("h2_exclude")
    private val blocks = strings("h2_cidrs")
    private val udp = ports("udp")
    private val tcp = ports("tcp")
    private val preferred = data.getString("recommended")
    private val port = data.getInt("recommended_port")
    private val global = strings("sni").map(::name).distinct()
    private val regions = data.getJSONObject("regions").let { obj ->
        obj.keys().asSequence().associateWith { key ->
            require(key in listOf("ru", "by", "kz", "cn", "ir", "tr"))
            strings(key, obj = obj).map(::name)
        }
    }

    init {
        require(data.get("schema") == 1 && data.getString("source").isNotBlank() && data.getString("checked").isNotBlank())
        require(blocks.toSet() == setOf("162.159.198.0/24", "162.159.199.0/24"))
        require(preferred in shared && port in tcp && port in udp)
        require(udpOnly.all { it in excluded } && excluded.containsAll(listOf("162.159.198.1", "162.159.199.1")))
        require((shared + tcpOnly).none { it in excluded } && tcpOnly.none { it in shared })
        require((shared + tcpOnly + udpOnly + excluded).all { inBlock(MasqueEdge(it, port)) })
    }

    // CIDRs are admission bounds for explicit inputs only. Never sample or expand them.
    private fun inBlock(edge: MasqueEdge) = blocks.any { edge.ip.substringBeforeLast('.') == it.substringBeforeLast('.') } &&
        edge.ip.substringAfterLast('.').toInt() in 1..254

    fun defaults(region: MasqueRegion): List<String> {
        val key = if (region == MasqueRegion.AUTO) Locale.getDefault().country else region.name
        if (region == MasqueRegion.CUSTOM) return emptyList()
        return (regions[key.lowercase(Locale.ROOT)].orEmpty() + global).distinct()
    }

    private fun tokens(value: String, max: Int = 16): List<String> {
        require(value.length <= 4096)
        return value.trim().split(Regex("[,;\\s]+")).filter(String::isNotBlank).distinct()
            .also { require(it.size <= max) }
    }

    private fun name(value: String): String {
        require(value.all { it.code < 128 })
        MasqueExporter.validate(MasqueExporter.Settings(http = Http.H3, sni = value))
        return value.lowercase(Locale.ROOT)
    }

    fun names(o: MasqueOptions): List<String> =
        (o.names?.let { tokens(it, 32).map(::name).distinct() } ?: defaults(o.region)).also { require(it.isNotEmpty()) }

    fun roll(o: MasqueOptions, previous: String, random: Random): String {
        val all = names(o)
        return all.filterNot { it.equals(previous, true) }.ifEmpty { all }.random(random)
    }

    private fun edges(raw: String, h2: Boolean) = tokens(raw).map(MasqueEdge::parse).onEach { edge ->
        require(inBlock(edge))
        if (h2) require(edge.ip !in excluded) else require(edge.ip in shared || edge.ip in udpOnly)
    }

    fun validate(ms: MasqueExporter.Settings, o: MasqueOptions) {
        MasqueExporter.validate(ms)
        require(o.budget in 1..15)
        if (o.mode.active) require(ms.format == Format.NF_CORE)
        if (o.sniMode == SniMode.RANDOM || o.names != null || o.mode != MasqueMode.MANUAL && o.sniMode != SniMode.CUSTOM) names(o)
        if (o.mode == MasqueMode.MANUAL) return
        if (ms.primary.isNotBlank() && (ms.http != Http.H2 || ms.format != Format.NF_CORE)) {
            val edge = MasqueEdge.parse(ms.primary)
            require(if (ms.http == Http.H2) inBlock(edge) && edge.ip !in excluded else edge.ip in shared || edge.ip in udpOnly)
        }
        edges(o.extraH2, true)
        edges(o.extraH3, false)
        (tokens(o.tcp) + tokens(o.udp)).forEach(MasqueEdge::port)
        if (ms.format == Format.NF_CORE && ms.http != Http.H3) {
            val edge = MasqueEdge(ms.http2Address, MasqueEdge.port(ms.http2Port))
            require(inBlock(edge) && edge.ip !in excluded)
        }
    }

    fun candidates(account: MasqueAccount, ms: MasqueExporter.Settings, o: MasqueOptions,
                   random: Random = Random.Default, h3Only: Boolean = false): List<MasqueCandidate> {
        validate(ms, o)
        val registered = MasqueEdge(account.server, account.port)
        val primary = if (ms.primary.isBlank() || ms.format == Format.NF_CORE && ms.http == Http.H2)
            registered else MasqueEdge.parse(ms.primary)
        val h2 = if (ms.format == Format.NF_CORE && ms.http != Http.H3)
            MasqueEdge(ms.http2Address, MasqueEdge.port(ms.http2Port)) else MasqueEdge(preferred, port)
        val selected = if (ms.http == Http.H2 && ms.format == Format.NF_CORE) h2 else primary
        val manual = MasqueChoice(ms.format, ms.http, selected, h2.takeIf { ms.http == Http.AUTO }, ms.sni)
        if (o.mode == MasqueMode.MANUAL) {
            if (ms.http == Http.H2) selected.checkTcp()
            return listOf(MasqueCandidate(manual, "MANUAL"))
        }
        require(primary == registered || primary.ip in shared ||
            (ms.http != Http.H2 && primary.ip in udpOnly) || (ms.http == Http.H2 && inBlock(primary)))
        val result = linkedMapOf<MasqueChoice, String>()
        fun add(http: Http, edge: MasqueEdge, source: String, sni: String = ms.sni) {
            if (h3Only && http != Http.H3) return
            if (o.mode.active && o.onlySelectedHttp && ms.http != Http.AUTO && http != ms.http) return
            if (http == Http.H2 && edge.ip in excluded) return
            if (http != Http.H2 && (edge.ip in tcpOnly ||
                edge.ip != registered.ip && edge.ip !in shared && edge.ip !in udpOnly)) return
            val choice = MasqueChoice(ms.format, http, edge, h2.takeIf { http == Http.AUTO }, sni)
            if (choice !in result) result[choice] = source
        }
        val snis = if (o.sniMode == SniMode.CUSTOM) emptyList() else names(o).filterNot { it.equals(ms.sni, true) }
        if (!o.automatic) {
            add(ms.http, selected, "FIXED")
            for (sni in snis) add(ms.http, selected, "SNI", sni)
        } else {
            // The registered address is a UDP peer. Auto is one strategy with a separate TCP fallback.
            add(if (ms.http == Http.AUTO) Http.AUTO else Http.H3, registered, "REGISTERED")
            add(ms.http, selected, "EDITOR")
            add(Http.H2, MasqueEdge(preferred, port), "RECOMMENDED")
            val first = if (ms.http == Http.H3) Http.H3 else Http.H2
            val second = if (first == Http.H2) Http.H3 else Http.H2
            // An editable H2 address in a single-endpoint format is never a QUIC seed.
            fun host(http: Http) = when {
                http == Http.H2 -> h2
                ms.http == Http.H2 -> registered
                else -> primary
            }
            val tcpPorts = tokens(o.tcp).map(MasqueEdge::port).ifEmpty { tcp }
            val udpPorts = tokens(o.udp).map(MasqueEdge::port).ifEmpty { udp }
            fun portList(http: Http) = if (http == Http.H2) tcpPorts else udpPorts
            for (http in listOf(first, second)) {
                portList(http).firstOrNull { it != host(http).port }?.let { add(http, host(http).copy(port = it), "PORT") }
            }
            val user = mapOf(Http.H2 to edges(o.extraH2, true), Http.H3 to edges(o.extraH3, false))
            val hosts = mapOf(Http.H2 to (shared + tcpOnly), Http.H3 to (shared + udpOnly))
            val alternates = hosts.mapValues { (http, ips) -> user.getValue(http) + ips.map { MasqueEdge(it, port) } }
            fun alternate(http: Http) = alternates.getValue(http)
            for (http in listOf(first, second)) {
                alternate(http).firstOrNull { it != host(http) }?.let { add(http, it, "POOL") }
                if (http == first) snis.firstOrNull()?.let { add(http, host(http), "SNI", it) }
            }
            if (ms.format == Format.NF_CORE) add(Http.AUTO, primary, "AUTO")
            for (i in 0 until 16) {
                for (http in listOf(first, second)) {
                    alternate(http).getOrNull(i)?.let { add(http, it, "POOL") }
                    portList(http).getOrNull(i)?.let { add(http, host(http).copy(port = it), "PORT") }
                    snis.getOrNull(i)?.let { add(http, host(http), "SNI", it) }
                }
            }
        }
        require(result.isNotEmpty())
        val candidates = result.map { MasqueCandidate(it.key, it.value) }
        return if (o.mode == MasqueMode.RANDOM) listOf(candidates.random(random)) else candidates
    }
}
