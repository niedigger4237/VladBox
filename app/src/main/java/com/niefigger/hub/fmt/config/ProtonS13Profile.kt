package com.niefigger.hub.fmt.config

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.niefigger.hub.SingBoxOptions.CustomSingBoxOption
import com.niefigger.hub.config.wireguard.proton.ProtonNativeExporter
import com.niefigger.hub.fmt.wireguard.ProtonTcpJson
import org.json.JSONObject

/** Explicit S13 endpoint, never an editable plain WireGuard fallback. */
internal object ProtonS13Profile {
    fun recognizes(node: JSONObject): Boolean =
        node.opt("transport") == "proton_udp_byedpi" || node.has("byedpi")

    fun isProfile(bean: ConfigBean): Boolean = bean.type == 1 &&
        runCatching { recognizes(JSONObject(bean.config)) }.getOrDefault(false)

    private fun validated(node: JSONObject): JSONObject {
        require(node.opt("transport") == "proton_udp_byedpi") { "S13 transport is missing" }
        val opts = node.getJSONObject("byedpi")
        val strategy = opts.opt("strategy") as? String ?: error("Missing S13 strategy")
        require(opts.opt("adaptive") == (strategy == "adaptive")) { "Invalid S13 adaptive flag" }
        val allowed = mutableSetOf("strategy", "adaptive")
        if (ProtonNativeExporter.hasL1(strategy)) allowed += "l1_domain"
        if (ProtonNativeExporter.hasJunk(strategy)) allowed += listOf("jc", "jmin", "jmax")
        require(opts.keys().asSequence().all { it in allowed }) { "Unsupported S13 option" }
        fun integer(name: String, fallback: Int): Int {
            if (!opts.has(name)) return fallback
            val n = opts.opt(name) as? Number ?: error("Invalid S13 number")
            require(n.toDouble() == n.toInt().toDouble()) { "Invalid S13 integer" }
            return n.toInt()
        }
        val settings = ProtonNativeExporter.HybridSettings(
            if (opts.has("l1_domain")) opts.opt("l1_domain") as? String ?: error("Invalid L1 domain") else "example.com",
            integer("jc", 3), integer("jmin", 32), integer("jmax", 128)
        )
        if (ProtonNativeExporter.hasJunk(strategy)) {
            require(listOf("jc", "jmin", "jmax").count(opts::has) in setOf(0, 3)) { "Incomplete S13 junk settings" }
        }
        val plain = JSONObject(node.toString()).apply { remove("transport"); remove("byedpi") }
        require(plain.keys().asSequence().all {
            it in setOf("type", "tag", "address", "private_key", "mtu", "peers")
        }) { "Unsupported S13 endpoint field" }
        ProtonTcpJson.parseGenerated(plain)
        val verified = ProtonNativeExporter.diagnostic(ProtonNativeExporter.Output(plain.toString(), emptyList()), strategy, settings)
        return JSONObject(verified.endpointJson)
    }

    fun parse(node: JSONObject, displayName: String = ""): ConfigBean {
        val checked = validated(node)
        val peer = checked.getJSONArray("peers").getJSONObject(0)
        return ConfigBean().apply {
            initializeDefaultValues()
            type = 1
            serverAddress = peer.getString("address")
            serverPort = peer.getInt("port")
            name = displayName.ifBlank { checked.getString("tag") } +
                " · S13 " + checked.getJSONObject("byedpi").getString("strategy")
            config = checked.toString(2)
        }
    }

    fun render(bean: ConfigBean, tag: String): CustomSingBoxOption {
        require(isProfile(bean))
        require(bean.customConfigJson.isBlank() && bean.customOutboundJson.isBlank()) {
            "S13 does not support profile JSON overrides"
        }
        val checked = validated(JSONObject(bean.config)).put("tag", tag)
        return CustomSingBoxOption(checked.toString())
    }

    // Recheck after global/profile JSON merging. A changed or absent transport must never
    // silently run as ordinary WireGuard. Only experimental endpoint tags are checked.
    fun checkRuntime(config: JsonObject, expected: List<CustomSingBoxOption>) {
        if (expected.isEmpty()) return
        fun nodes(key: String): List<JsonObject> =
            config.getAsJsonArray(key)?.map { it.asJsonObject }.orEmpty()
        val endpoints = nodes("endpoints")
        val outbounds = nodes("outbounds")
        for (option in expected) {
            val target = JsonParser.parseString(option.config).asJsonObject
            val tag = target.get("tag").asString
            val actual = endpoints.filter { it.get("tag")?.asString == tag }
            require(actual.size == 1 && actual.single() == target &&
                outbounds.none { it.get("tag")?.asString == tag }) {
                "Custom configuration changed a managed S13 endpoint"
            }
            require((endpoints + outbounds).none { it.get("detour")?.asString == tag }) {
                "S13 requires a standalone endpoint"
            }
        }
    }
}
