package com.niefigger.hub.bg.core

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException

/** Presentation data only. No identifiers, addresses, keys or config are serialized. */
internal data class SessionDiagnosticItem(
    val kind: String,
    val state: String,
    val httpMajor: Int = 0,
    val failures: Int = 0,
    val transportReady: Boolean = false,
    val deviceState: String = "unknown",
    val peers: Long = 0,
    val none: Long = 0,
    val handshaking: Long = 0,
    val established: Long = 0,
    val expired: Long = 0,
    val unknown: Long = 0,
)

internal data class SessionDiagnosticSnapshot(
    val result: String,
    val items: List<SessionDiagnosticItem> = emptyList(),
    val truncated: Boolean = false,
)

internal object SessionDiagnostics {
    const val MAX_ITEMS_PER_KIND = 8
    const val MAX_ITEMS = MAX_ITEMS_PER_KIND * 2
    private const val MAX_CONFIG_CHARS = 2_097_152
    private const val MAX_WIRE_CHARS = 24_576
    private val results = setOf("sampled", "unavailable", "root_unsupported", "no_targets", "invalid_config")
    private val states = setOf(
        "no_session", "connecting", "retry_wait", "session_published", "cancelled",
        "outbound_pending", "outbound_unavailable", "outbound_unsupported", "service_unavailable",
        "invalid_tag", "outbound_not_found", "busy", "sampled", "partial",
        "transport_unavailable", "transport_not_ready", "endpoint_not_found", "endpoint_unsupported",
        "unknown", "unavailable"
    )
    private val deviceStates = setOf("up", "down", "closed", "unknown")

    fun unavailable() = SessionDiagnosticSnapshot("unavailable")

    private fun sanitize(kind: String, item: SessionDiagnosticItem): SessionDiagnosticItem {
        val state = item.state.takeIf { it in states } ?: "unknown"
        return if (kind == "masque") SessionDiagnosticItem(
            kind, state, item.httpMajor.takeIf { it == 2 || it == 3 } ?: 0,
            item.failures.coerceAtLeast(0),
        ) else SessionDiagnosticItem(
            kind, state, transportReady = item.transportReady,
            deviceState = item.deviceState.takeIf { it in deviceStates } ?: "unknown",
            peers = item.peers.coerceAtLeast(0), none = item.none.coerceAtLeast(0),
            handshaking = item.handshaking.coerceAtLeast(0), established = item.established.coerceAtLeast(0),
            expired = item.expired.coerceAtLeast(0), unknown = item.unknown.coerceAtLeast(0),
        )
    }

    /** Only exact configured protocol entries; the caller cannot request arbitrary tags. */
    fun collect(
        config: String,
        masque: (String) -> SessionDiagnosticItem,
        wireGuard: (String) -> SessionDiagnosticItem,
    ): SessionDiagnosticSnapshot {
        if (config.length > MAX_CONFIG_CHARS) return SessionDiagnosticSnapshot("invalid_config")
        val root = try {
            JsonParser.parseString(config).asJsonObject
        } catch (_: Exception) {
            return SessionDiagnosticSnapshot("invalid_config")
        }
        // Validate both arrays before asking the native layer.
        val sections = listOf("outbounds" to "masque", "endpoints" to "wireguard")
        if (sections.any { (name, _) -> root.has(name) && !root.get(name).isJsonArray })
            return SessionDiagnosticSnapshot("invalid_config")
        val items = mutableListOf<SessionDiagnosticItem>()
        val seen = mutableSetOf<Pair<String, String>>()
        var truncated = false
        for ((name, kind) in sections) {
            val entries = root.getAsJsonArray(name) ?: continue
            var sampled = 0
            for (entry in entries) {
                if (!entry.isJsonObject) continue
                val obj = entry.asJsonObject
                if (obj.get("type").stringValue() != kind) continue
                val tag = obj.get("tag").stringValue()
                if (tag.isBlank() || tag.length > 256) {
                    truncated = true
                    continue
                }
                if ((kind to tag) in seen) continue
                if (sampled >= MAX_ITEMS_PER_KIND) {
                    truncated = true
                    break
                }
                seen.add(kind to tag)
                sampled++
                val item = try {
                    if (kind == "masque") masque(tag) else wireGuard(tag)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    SessionDiagnosticItem(kind, "unknown")
                }
                items.add(sanitize(kind, item))
            }
        }
        return SessionDiagnosticSnapshot(if (items.isEmpty()) "no_targets" else "sampled", items, truncated)
    }

    fun encode(snapshot: SessionDiagnosticSnapshot): String = JsonObject().apply {
        addProperty("result", snapshot.result.takeIf { it in results } ?: "unavailable")
        addProperty("truncated", snapshot.truncated || snapshot.items.size > MAX_ITEMS)
        add("items", JsonArray().apply {
            snapshot.items.take(MAX_ITEMS).filter { it.kind == "masque" || it.kind == "wireguard" }.forEach { raw ->
                val item = sanitize(raw.kind, raw)
                add(JsonObject().apply {
                    addProperty("kind", item.kind)
                    addProperty("state", item.state)
                    addProperty("http", item.httpMajor)
                    addProperty("failures", item.failures)
                    addProperty("ready", item.transportReady)
                    addProperty("device", item.deviceState)
                    addProperty("peers", item.peers)
                    addProperty("none", item.none)
                    addProperty("handshaking", item.handshaking)
                    addProperty("established", item.established)
                    addProperty("expired", item.expired)
                    addProperty("unknown", item.unknown)
                })
            }
        })
    }.toString()

    fun decode(raw: String): SessionDiagnosticSnapshot {
        if (raw.length > MAX_WIRE_CHARS) return unavailable()
        return try {
            val root = JsonParser.parseString(raw).asJsonObject
            val result = root.get("result").stringValue()
            if (result !in results) return unavailable()
            val entries = root.getAsJsonArray("items") ?: return unavailable()
            if (entries.size() > MAX_ITEMS || (result != "sampled" && entries.size() != 0) ||
                (result == "sampled" && entries.size() == 0)) return unavailable()
            val items = entries.map {
                val obj = it.asJsonObject
                val kind = obj.get("kind").stringValue()
                if (kind != "masque" && kind != "wireguard") return unavailable()
                sanitize(kind, SessionDiagnosticItem(
                    kind, obj.get("state").stringValue(),
                    obj.get("http").asInt, obj.get("failures").asInt,
                    obj.get("ready").asBoolean, obj.get("device").stringValue(),
                    obj.get("peers").asLong, obj.get("none").asLong, obj.get("handshaking").asLong,
                    obj.get("established").asLong, obj.get("expired").asLong, obj.get("unknown").asLong,
                ))
            }
            SessionDiagnosticSnapshot(result, items, root.get("truncated").asBoolean)
        } catch (_: Exception) {
            unavailable()
        }
    }

    private fun JsonElement?.stringValue(): String =
        if (this != null && isJsonPrimitive && asJsonPrimitive.isString) asString else ""
}
