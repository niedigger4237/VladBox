package com.niefigger.hub.bg.root

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Core JSON transformations; activation and runtime ownership remain with RootDaemon. */
internal fun withRootFlowMetadata(json: String, token: String, gson: Gson, username: String, socksPort: () -> Int): String {
    val root = com.google.gson.JsonParser.parseString(json).asJsonObject
    val inbound = root.getAsJsonArray("inbounds").firstOrNull {
        it.isJsonObject && it.asJsonObject.get("tag")?.asString == "socks-in"
    }?.asJsonObject ?: error("Managed SOCKS helper inbound is missing")
    require(inbound.get("type")?.asString == "socks" &&
        inbound.get("listen")?.asString == "127.0.0.1" &&
        inbound.get("listen_port")?.asInt == socksPort()) { "Invalid private SOCKS helper inbound" }
    inbound.add("users", JsonArray().apply {
        add(JsonObject().apply {
            addProperty("username", username)
            addProperty("password", token)
        })
    })
    return gson.toJson(root)
}

internal fun withRootTunDownstreams(json: String, tunDevice: String, names: List<String>, identity: List<String>, ipv6Prefixes: List<String>, gson: Gson, onExclusions: (List<String>) -> Unit): String {
    val root = com.google.gson.JsonParser.parseString(json).asJsonObject
    val inbound = findManagedRootTunInbound(root, tunDevice) ?: return json
    inbound.add("include_interface", strings(listOf("lo") + names))
    if (names.isNotEmpty()) {
        // Keep DHCP broadcast and the actual local downstream subnet out of the
        // native TUN route table. Do not bypass all private ranges or replace SRS.
        val existing = inbound.get("route_exclude_address")?.let { field ->
            if (field.isJsonArray) field.asJsonArray.map { it.asString } else listOf(field.asString)
        }.orEmpty()
        val local = identity.mapNotNull {
            RootTetherIdentity.ipv4Network(it.substringAfter(':').substringAfter(':'))
        }
        val ipv6 = inbound.getAsJsonArray("address")?.any { ':' in it.asString } == true
        val added = listOf("255.255.255.255/32", "169.254.0.0/16", "224.0.0.0/24") +
            local + if (ipv6) listOf("fe80::/10", "ff02::/16") +
                ipv6Prefixes else emptyList()
        inbound.add("route_exclude_address", strings((existing + added).distinct()))
        onExclusions(added.distinct())
    }
    return gson.toJson(root)
}

private fun strings(list: List<String>) = JsonArray().also { a -> list.forEach { a.add(it) } }
