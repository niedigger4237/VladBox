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
        require(opts.length() == 2 && opts.opt("adaptive") == false) { "S13 adaptive mode is unsupported" }
        val strategy = opts.opt("strategy") as? String ?: error("Missing S13 strategy")
        val plain = JSONObject(node.toString()).apply { remove("transport"); remove("byedpi") }
        require(plain.keys().asSequence().all {
            it in setOf("type", "tag", "address", "private_key", "mtu", "peers")
        }) { "Unsupported S13 endpoint field" }
        ProtonTcpJson.parseGenerated(plain)
        val verified = ProtonNativeExporter.diagnostic(ProtonNativeExporter.Output(plain.toString(), emptyList()), strategy)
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
