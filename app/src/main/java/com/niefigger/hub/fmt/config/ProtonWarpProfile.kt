package com.niefigger.hub.fmt.config

import com.niefigger.hub.SingBoxOptions.CustomSingBoxOption
import com.niefigger.hub.fmt.ProfileJsonNames
import com.niefigger.hub.fmt.wireguard.ProtonTcpJson
import com.niefigger.hub.config.wireguard.proton.ProtonMasqueChain
import com.niefigger.hub.config.wireguard.proton.ProtonChainDns
import com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg
import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import org.json.JSONObject
import org.json.JSONArray
import com.niefigger.hub.config.wireguard.proton.ProtonHandshake

/** A bounded, managed two-hop fragment stored in one existing ConfigBean row.
 * Not a raw config: Hub supplies the inbounds, global DNS policy and routing. */
internal object ProtonWarpProfile {
    private const val OUTER = ProtonMasqueChain.OUTER
    private const val EXIT = ProtonMasqueChain.EXIT
    private fun nodes(root: JSONObject, key: String): List<JSONObject> {
        if (!root.has(key)) return emptyList()
        val array = root.getJSONArray(key)
        return (0 until array.length()).map { array.getJSONObject(it) }
    }
    // Recognize the reserved generator graph, including broken versions of it;
    // validation must reject a broken chain rather than flattening its nodes.
    fun recognizes(root: JSONObject): Boolean {
        val nodes = listOf("endpoints", "outbounds").flatMap { key ->
            root.optJSONArray(key)?.let { array ->
                (0 until array.length()).mapNotNull { array.optJSONObject(it) }
            }.orEmpty()
        }
        val outer = nodes.any { it.optString("tag") == OUTER }
        val inner = nodes.any { it.optString("tag") == EXIT && it.optString("type") == "wireguard" }
        val link = nodes.any { it.optString("tag") == EXIT && it.optString("detour") == OUTER }
        return nodes.any { it.has(ProtonHandshake.KEY) } || link || (outer && (inner || root.optJSONObject("route")?.optString("final") == EXIT))
    }
    @JvmStatic fun recognizesText(text: String?): Boolean =
        !text.isNullOrBlank() && runCatching { recognizes(JSONObject(text)) }.getOrDefault(false)

    fun isProfile(bean: ConfigBean): Boolean = bean.type == 1 && recognizesText(bean.config)

    @JvmStatic fun isHandshake(bean: ConfigBean): Boolean = isProfile(bean) &&
        nodes(JSONObject(bean.config), "endpoints").any { it.has(ProtonHandshake.KEY) }

    private data class Graph(val outer: JSONObject, val inner: JSONObject)
    private fun graph(root: JSONObject): Graph =
        if (root.optJSONArray("endpoints")?.let { nodes ->
            (0 until nodes.length()).any { nodes.optJSONObject(it)?.has(ProtonHandshake.KEY) == true }
        } == true) HandshakeIssue.checked(Code.HD_STRUCTURE) { validateGraph(root) }
        else validateGraph(root)

    private fun validateGraph(root: JSONObject): Graph {
        require(recognizes(root) && root.keys().asSequence().all { it in setOf("endpoints", "outbounds", "route", "dns") }) { "Invalid Proton over WARP fragment" }
        val route = root.getJSONObject("route")
        require(route.length() == 1 && route.optString("final") == EXIT)
        val endpoints = nodes(root, "endpoints")
        val outbounds = nodes(root, "outbounds")
        val all = endpoints + outbounds
        require(all.size == 2 && all.map { it.getString("tag") }.toSet() == setOf(OUTER, EXIT))
        val inner = endpoints.single { it.optString("tag") == EXIT }
        val outer = all.single { it.optString("tag") == OUTER }
        require(!outer.has("detour") && !outer.has(ProtonHandshake.KEY))
        if (inner.has(ProtonHandshake.KEY)) ProtonHandshake.validate(root, inner, outer)
        else require(inner.optString("detour") == OUTER)
        require(inner.optString("type") == "wireguard" && inner.optString("transport", "udp") in setOf("", "udp"))
        fun validateWireGuard(node: JSONObject, awg: Boolean) {
            require(node.optString("type") == "wireguard" && !node.optBoolean("system") &&
                node.optInt("listen_port") == 0 && node.optString("transport", "udp") in setOf("", "udp"))
            require(node.has("amnezia") == awg)
            val clone = JSONObject(node.toString()).apply { remove("detour"); remove("amnezia"); remove(ProtonHandshake.KEY) }
            ProtonTcpJson.parseGenerated(clone)
            require(clone.getJSONArray("peers").getJSONObject(0).getInt("port") in 1..65535)
            ProtonMasqueChain.requireNumericPeer(node)
            if (awg) {
                val options = node.getJSONObject("amnezia")
                require(options.length() > 0 && options.keys().asSequence().all {
                    it in setOf("jc","jmin","jmax","s1","s2","s3","s4","h1","h2","h3","h4","i1","i2","i3","i4","i5","ip","id","ib")
                })
                ProtonNativeAwg.validate(options)
            }
        }
        validateWireGuard(inner, false)
        when (outer.optString("type")) {
            "masque" -> {
                require(outbounds.size == 1 && endpoints.size == 1)
                MasqueImport.validate(outer)
            }
            "wireguard" -> {
                require(outbounds.isEmpty() && endpoints.size == 2)
                validateWireGuard(outer, true)
            }
            else -> error("Unsupported WARP transport")
        }
        if (root.has("dns")) {
            ProtonChainDns.validate(root.getJSONObject("dns"))
        }
        return Graph(outer, inner)
    }

    fun parse(root: JSONObject, fileName: String = ""): ConfigBean {
        val g = graph(root)
        return ConfigBean().apply {
            initializeDefaultValues()
            type = 1
            config = root.toString(2)
            name = ProfileJsonNames.fileName(fileName)
                ?: if (g.inner.has(ProtonHandshake.KEY)) "Proton Handshake Detour" else if (g.outer.optString("type") == "masque") "Proton over MASQUE" else "Proton over AmneziaWG"
        }
    }

    fun validate(root: JSONObject): Boolean = runCatching { graph(root); true }.getOrDefault(false)

    /** Portable managed JSON, not a service-mode-dependent full runtime config. */
    fun export(bean: ConfigBean): String {
        require(isProfile(bean))
        require(bean.customConfigJson.isBlank() && bean.customOutboundJson.isBlank()) {
            "Proton over WARP does not support profile JSON overrides"
        }
        val root = JSONObject(bean.config)
        graph(root)
        return root.toString(2)
    }

    class Rendered(val outer: CustomSingBoxOption, val inner: CustomSingBoxOption, val outerEndpoint: Boolean) {
        override fun toString() = "ProtonWarpProfile(redacted)"
    }

    fun render(bean: ConfigBean, exitTag: String, outerTag: String): Rendered {
        require(isProfile(bean) && !isHandshake(bean) && exitTag != outerTag)
        require(bean.customConfigJson.isBlank() && bean.customOutboundJson.isBlank()) { "Proton over WARP does not support profile JSON overrides" }
        val g = graph(JSONObject(bean.config))
        val outer = JSONObject(g.outer.toString()).put("tag", outerTag)
        val inner = JSONObject(g.inner.toString()).put("tag", exitTag).put("detour", outerTag)
        return Rendered(CustomSingBoxOption(outer.toString()), CustomSingBoxOption(inner.toString()),
            outer.optString("type") == "wireguard")
    }
}
