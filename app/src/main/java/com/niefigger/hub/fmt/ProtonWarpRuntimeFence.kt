package com.niefigger.hub.fmt

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** The outer WARP hop is private to its inner Proton endpoint.
 * Check the final merged graph, not the pre-override representation.
 * Ordinary Direct/Proxy routing and DNS choices remain user-controlled.
 */
internal object ProtonWarpRuntimeFence {
    class Chain(val exit: String, val outer: String, val innerJson: String,
                val outerJson: String, val outerEndpoint: Boolean) {
        override fun toString() = "ProtonWarpRuntimeChain(redacted)"
    }

    fun check(config: JsonObject, chains: List<Chain>) {
        if (chains.isEmpty()) return
        fun objects(root: JsonObject, key: String): List<JsonObject> =
            root.getAsJsonArray(key)?.map { it.asJsonObject }.orEmpty()
        fun string(node: JsonObject, key: String): String? =
            node.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val endpoints = objects(config, "endpoints")
        val outbounds = objects(config, "outbounds")
        val all = endpoints + outbounds
        val privateTags = chains.map { it.outer }.toSet()
        require(privateTags.size == chains.size) { "Duplicate WARP outer hop" }
        for (chain in chains) {
            val inner = endpoints.singleOrNull { string(it, "tag") == chain.exit }
            val outer = (if (chain.outerEndpoint) endpoints else outbounds)
                .singleOrNull { string(it, "tag") == chain.outer }
            require(inner == JsonParser.parseString(chain.innerJson).asJsonObject &&
                outer == JsonParser.parseString(chain.outerJson).asJsonObject) {
                "Custom configuration changed a managed Proton over WARP endpoint"
            }
            require(string(requireNotNull(inner), "detour") == chain.outer &&
                string(requireNotNull(outer), "detour").isNullOrEmpty()) { "Invalid WARP chain detour" }
        }
        fun rejectOuter(node: JsonObject, key: String) {
            require(string(node, key) !in privateTags) { "WARP outer hop is not a standalone route" }
        }
        for (node in all) {
            val tag = string(node, "tag")
            if (chains.none { it.exit == tag && it.outer == string(node, "detour") }) {
                rejectOuter(node, "detour")
            }
            rejectOuter(node, "default")
            val members = node.get("outbounds")
            if (members?.isJsonArray == true) {
                require(members.asJsonArray.none { it.isJsonPrimitive && it.asString in privateTags }) {
                    "WARP outer hop cannot be a selector member"
                }
            }
        }
        val route = config.getAsJsonObject("route")
        rejectOuter(route, "final")
        fun rules(node: JsonObject) {
            rejectOuter(node, "outbound")
            objects(node, "rules").forEach(::rules)
        }
        objects(route, "rules").forEach(::rules)
        objects(route, "rule_set").forEach { rejectOuter(it, "download_detour") }
        config.getAsJsonObject("dns")?.let { dns ->
            objects(dns, "servers").forEach { rejectOuter(it, "detour") }
        }
    }
}
