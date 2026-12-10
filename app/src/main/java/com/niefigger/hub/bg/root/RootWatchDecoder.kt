package com.niefigger.hub.bg.root

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** asteriskd v2.3.2, control protocol 2. Only observations for the
 * supervisor PID and mode confirmed by our own startup are accepted. */
internal class RootWatchDecoder(private val expectedPid: Int, private val expectedMode: String) {
    private var initial = false
    private var sequence = 0L
    private var ended = false

    fun accept(line: String): RootHealth? = runCatching {
        if (ended || line.length > MAX_LINE) return null
        val root = JsonParser.parseString(line).asJsonObject
        if (number(root, "protocolVersion") != 2L) return null
        val snapshot: JsonObject
        var nextSequence = sequence
        if (!initial) {
            if (root.get("requestId")?.asString != "watch") return null
            val result = root.getAsJsonObject("result") ?: return null
            if (result.get("code")?.asString == "not_running") {
                initial = true
                ended = true
                return RootHealth.ABSENT
            }
            if (result.get("code")?.asString != "ok") return null
            snapshot = result.getAsJsonObject("snapshot") ?: return null
        } else {
            val event = root.getAsJsonObject("event") ?: return null
            val next = number(event, "sequence") ?: return null
            if (next <= sequence) return null
            val type = event.get("type")?.asString ?: return null
            if (type !in setOf("starting", "running", "rules-changed", "stopping",
                    "stopped", "core-exited", "helper-failed", "failed", "paused")) return null
            snapshot = event.getAsJsonObject("snapshot") ?: return null
            if (type in setOf("stopped", "failed") && snapshot.get("phase")?.asString != type) return null
            nextSequence = next
        }
        if (number(snapshot, "supervisorPid") != expectedPid.toLong() ||
            snapshot.get("mode")?.asString != expectedMode ||
            snapshot.get("owner")?.asString != "asteriskbox") return null
        val health = RootHealth.parse(JsonObject().apply {
            addProperty("code", "ok")
            add("snapshot", snapshot)
        }, "asteriskbox")
        if (health == RootHealth.UNKNOWN) return null
        initial = true
        sequence = nextSequence
        health
    }.getOrNull()

    private fun number(obj: JsonObject, key: String): Long? =
        obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toLongOrNull()

    companion object { const val MAX_LINE = 65536 }
}
