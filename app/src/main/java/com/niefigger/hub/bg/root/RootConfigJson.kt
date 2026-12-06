package com.niefigger.hub.bg.root

import com.google.gson.Gson
import com.google.gson.JsonObject

/** Pure JSON reads and log transformation; retain the caller's serializer and native identities. */
internal fun findManagedRootTunInbound(root: JsonObject, tunDevice: String): JsonObject? = root.getAsJsonArray("inbounds")?.firstOrNull {
        it.isJsonObject && it.asJsonObject.get("type")?.asString == "tun" &&
            it.asJsonObject.get("interface_name")?.asString == tunDevice
    }?.asJsonObject

internal fun readRootTunInterfaces(json: String, tunDevice: String, internalInterfaces: Set<String>): List<String> {
    val root = com.google.gson.JsonParser.parseString(json).asJsonObject
    val inbound = root.getAsJsonArray("inbounds")?.firstOrNull {
        it.isJsonObject && it.asJsonObject.get("type")?.asString == "tun" &&
            it.asJsonObject.get("interface_name")?.asString == tunDevice
    }?.asJsonObject ?: return emptyList()
    val field = inbound.get("include_interface") ?: return emptyList()
    val names = if (field.isJsonArray) field.asJsonArray.map { it.asString }
        else if (field.isJsonPrimitive) listOf(field.asString) else emptyList()
    return names.filter { RootInterfacePolicy.exactInterface.matches(it) && it !in internalInterfaces }.distinct()
}

internal fun withRootLogFile(json: String, gson: Gson, coreLogPath: () -> String): String = try {
    val o = com.google.gson.JsonParser.parseString(json).asJsonObject
    val log = if (o.has("log") && o.get("log").isJsonObject) o.getAsJsonObject("log") else JsonObject().also { o.add("log", it) }
    log.addProperty("output", coreLogPath())
    log.addProperty("timestamp", true)
    gson.toJson(o)
} catch (e: Exception) { json }
