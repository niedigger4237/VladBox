package com.niefigger.hub.fmt.config

import com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.ProfileJsonNames
import com.niefigger.hub.fmt.wireguard.ProtonTcpJson
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean
import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.util.JavaUtil
import org.json.JSONArray
import org.json.JSONObject

/** Portable snapshot. Local database IDs never become runtime dependencies. */
internal object MasqueHandshake {
    const val KEY = "nf_masque_handshake_detour"
    private const val EXIT = "proxy"
    private const val HELPER = "hd5-helper"
    private const val DNS = "hd5-dns"
    private val forbidden = setOf("detour", "nf_handshake_detour", "handshake_detour",
        "handshake_detour_warmup", "bind_interface", "inet4_bind_address", "inet6_bind_address",
        "bind_address_no_port", "protect_path", "routing_mark", "reuse_addr", "netns", "connect_timeout",
        "network_strategy", "network_type", "fallback_network_type", "domain_resolver",
        "tcp_fast_open", "tcp_multi_path", "udp_fragment", "domain_strategy", "fallback_delay")

    data class Settings(
        val address: String = MasqueExporter.DEFAULT_NF_H2_ADDRESS, val port: String = "443",
        val warmup: Boolean = false, val early: Boolean = false,
    )

    class Snapshot internal constructor(private val json: String) {
        fun node() = JSONObject(json)
        override fun toString() = "HD5 helper (redacted)"
    }

    private fun nodes(root: JSONObject, name: String): List<JSONObject> {
        if (!root.has(name)) return emptyList()
        val items = root.getJSONArray(name)
        return (0 until items.length()).map { items.getJSONObject(it) }
    }

    fun recognizes(root: JSONObject): Boolean = root.has(KEY) ||
        listOf("outbounds", "endpoints").any { k ->
            root.optJSONArray(k)?.let { a ->
                (0 until a.length()).any { i ->
                    a.optJSONObject(i)?.let { it.has(KEY) || it.opt("tag") == HELPER } == true
                }
            } == true
        }

    @JvmStatic fun recognizesText(text: String?) = !text.isNullOrBlank() &&
        runCatching { recognizes(JSONObject(text)) }.getOrDefault(false)
    fun isProfile(bean: ConfigBean) = bean.type == 1 && recognizesText(bean.config)

    private fun ipv4(value: String, public: Boolean = true): Long {
        val bytes = value.split('.')
        require(bytes.size == 4 && bytes.all { it.matches(Regex("0|[1-9][0-9]{0,2}")) && it.toInt() <= 255 })
        val (a, b) = bytes.map(String::toInt)
        if (public) require(a in 1..223 && a != 127 && a != 10 && !(a == 169 && b == 254) &&
            !(a == 172 && b in 16..31) && !(a == 192 && b == 168))
        return bytes.fold(0L) { n, byte -> (n shl 8) or byte.toLong() }
    }

    fun checkSettings(s: Settings) {
        ipv4(s.address)
        MasqueExporter.validate(MasqueExporter.Settings(http2Address = s.address, http2Port = s.port))
    }

    private fun fixed(node: JSONObject, main: Boolean) {
        require(MasqueImport.isMasque(node))
        MasqueImport.validate(node)
        require(node.getJSONObject("credentials").has("ipv4"))
        ipv4(node.getString("address"))
        require(forbidden.none(node::has) && !node.optBoolean("auto_http2") &&
            node.opt("use_ipv6") in listOf(null, false))
        if (main) require(!node.optBoolean("use_http2") && !node.has("udp_initial_packet_size"))
    }

    fun canEnable(node: JSONObject) = runCatching {
        require(!recognizes(node))
        fixed(node, true)
    }.isSuccess

    private fun checkHelper(node: JSONObject, h2: String) {
        require(node.opt("tag") == HELPER && !node.has(KEY) && forbidden.none(node::has))
        if (MasqueImport.isMasque(node)) return fixed(node, false)
        require(node.opt("type") == "wireguard" && node.opt("transport") in listOf(null, "udp") &&
            !node.optBoolean("system") && node.optInt("listen_port") == 0 && !node.has("nf_awg_adaptive_recovery"))
        val copy = JSONObject(node.toString())
        if (copy.has("amnezia")) {
            val awg = copy.getJSONObject("amnezia")
            require(awg.length() > 0 && awg.keys().asSequence().all {
                it in setOf("jc","jmin","jmax","s1","s2","s3","s4","h1","h2","h3","h4","i1","i2","i3","i4","i5","ip","id","ib")
            })
            ProtonNativeAwg.validate(awg)
            copy.remove("amnezia")
        }
        val wg = ProtonTcpJson.parseGenerated(copy)
        ipv4(wg.serverAddress)
        require(wg.serverPort in 1..65535)
        require(wg.localAddress.split(',', '\n').any { ':' !in it && it.isNotBlank() })
        val target = ipv4(h2)
        require(wg.wgAllowedIps.split(',', '\n').any {
            val cidr = it.trim().split('/')
            if (':' in it || cidr.size != 2) false else {
                val bits = cidr[1].toInt()
                require(bits in 0..32)
                (ipv4(cidr.first(), false) xor target) ushr (32 - bits) == 0L
            }
        })
    }

    fun snapshot(bean: AbstractBean, h2: String): Snapshot {
        require(bean.customConfigJson.isNullOrBlank() && bean.customOutboundJson.isNullOrBlank())
        val node = when (bean) {
            is ConfigBean -> {
                require(bean.type == 1 && !recognizesText(bean.config))
                MasqueImport.normalize(JSONObject(bean.config))
            }
            is WireGuardBean -> JSONObject(JavaUtil.gson.toJson(buildSingBoxEndpointWireguardBean(bean).asMap()))
            else -> error("Unsupported HD5 helper")
        }.put("tag", HELPER)
        checkHelper(node, h2)
        return Snapshot(node.toString())
    }

    private fun dns() = JSONObject().put("final", DNS).put("servers", JSONArray().put(
        JSONObject().put("tag", DNS).put("type", "udp").put("server", "1.1.1.1")
            .put("server_port", 53).put("detour", EXIT)))

    private fun primary(root: JSONObject) = nodes(root, "outbounds").single { it.opt("tag") == EXIT }
    private fun helper(root: JSONObject) = (nodes(root, "outbounds") + nodes(root, "endpoints")).single { it.opt("tag") == HELPER }

    fun settings(root: JSONObject): Settings {
        val hd = primary(root).getJSONObject(KEY)
        require(hd.opt("helper") == HELPER && hd.opt("h2_address") is String &&
            hd.opt("h2_port") is Number && hd.getDouble("h2_port") == hd.getInt("h2_port").toDouble())
        for (k in listOf("warmup", "early")) require(!hd.has(k) || hd.opt(k) is Boolean)
        return Settings(hd.getString("h2_address"), hd.getInt("h2_port").toString(),
            hd.optBoolean("warmup"), hd.optBoolean("early")).also(::checkSettings)
    }

    private fun checkGraph(root: JSONObject) {
        require(root.keys().asSequence().all { it in setOf("outbounds", "endpoints", "route", "dns") })
        val route = root.getJSONObject("route")
        require(route.length() == 1 && route.opt("final") == EXIT)
        require(com.google.gson.JsonParser.parseString(root.getJSONObject("dns").toString()) ==
            com.google.gson.JsonParser.parseString(dns().toString()))
        val main = primary(root)
        val via = helper(root)
        val endpoints = nodes(root, "endpoints")
        require(nodes(root, "outbounds").size + endpoints.size == 2 &&
            endpoints.size == (if (MasqueImport.isMasque(via)) 0 else 1))
        require(main.opt("nf_managed_client") == true)
        fixed(main, true)
        checkHelper(via, settings(root).address)
        require(via.optJSONObject("credentials")?.opt("private_key") != main.getJSONObject("credentials").opt("private_key"))
    }

    fun validate(root: JSONObject) = runCatching { checkGraph(root) }.isSuccess

    fun update(input: JSONObject, s: Settings, selected: Snapshot? = null): JSONObject {
        val existing = recognizes(input)
        if (existing) checkGraph(input) else require(canEnable(input))
        val main = JSONObject((if (existing) primary(input) else input).toString())
        val hd = main.optJSONObject(KEY) ?: JSONObject()
        val via = selected?.node() ?: JSONObject(helper(input).toString())
        main.put("tag", EXIT).put("nf_managed_client", true).put(KEY, hd.put("helper", HELPER)
            .put("h2_address", s.address).put("h2_port", s.port.toInt())
            .put("warmup", s.warmup).put("early", s.early))
        val out = JSONArray().put(main)
        val root = JSONObject().put("outbounds", out).put("route", JSONObject().put("final", EXIT)).put("dns", dns())
        if (MasqueImport.isMasque(via)) out.put(via) else root.put("endpoints", JSONArray().put(via))
        return root.also(::checkGraph)
    }

    fun disable(root: JSONObject): JSONObject {
        checkGraph(root)
        return JSONObject(primary(root).toString()).apply { remove(KEY) }
    }

    fun parse(root: JSONObject, fileName: String = ""): ConfigBean {
        checkGraph(root)
        return ConfigBean().apply {
            initializeDefaultValues()
            type = 1
            config = root.toString(2)
            name = ProfileJsonNames.fileName(fileName) ?: "MASQUE Handshake Detour"
        }
    }

    fun export(bean: ConfigBean): String {
        require(isProfile(bean) && bean.customConfigJson.isNullOrBlank() && bean.customOutboundJson.isNullOrBlank())
        return JSONObject(bean.config).also(::checkGraph).toString(2)
    }
}

internal object ManagedHandshake {
    fun isHandshake(bean: ConfigBean) = MasqueHandshake.isProfile(bean) || ProtonWarpProfile.isHandshake(bean)
    fun export(bean: ConfigBean) = if (MasqueHandshake.isProfile(bean)) MasqueHandshake.export(bean)
        else ProtonWarpProfile.export(bean)
}
