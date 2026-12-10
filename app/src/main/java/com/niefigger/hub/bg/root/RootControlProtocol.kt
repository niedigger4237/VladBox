package com.niefigger.hub.bg.root

import com.google.gson.JsonObject

/** Decode the existing native protocol envelope without interpreting health or ownership. */
internal fun parseRootControlResult(raw: String, command: String): JsonObject? = runCatching {
    val envelope = com.google.gson.JsonParser.parseString(raw).asJsonObject
    val version = envelope.get("protocolVersion") ?: return null
    if (!version.isJsonPrimitive || !version.asJsonPrimitive.isNumber ||
        version.asString.toIntOrNull() != 2 || envelope.get("requestId")?.asString != command) return null
    envelope.getAsJsonObject("result")
}.getOrNull()
