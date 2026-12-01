package io.nekohasekai.sagernet.bg.proto

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.ChainStatisticsConfig
import io.nekohasekai.sagernet.fmt.ChainTrafficMapping
import org.json.JSONObject

/** Pure decoding policy: no guessed zeros, no cross-chain or unknown counter keys. */
internal object ChainStatisticsSnapshotPolicy {
    private const val MAX_COUNTERS = 1024
    private const val MAX_PLAN_BYTES = 160_000
    const val MAX_RESPONSE_CHARS = 1_000_000

    data class Bytes(val rx: Long, val tx: Long)
    data class HopLabel(val name: String, val protocol: String)

    fun encodePlan(chain: ChainTrafficMapping, plan: ChainStatisticsConfig.Plan): String {
        if (chain.hops.isEmpty() || chain.hops.size > MAX_COUNTERS) return ""
        val array = JsonArray()
        chain.hops.indices.forEach { index ->
            val source = plan.source(chain, index)
            array.add(JsonObject().apply {
                addProperty("kind", source.kind.name)
                addProperty("name", chain.hops[index].name.take(200))
                addProperty("protocol", chain.hops[index].protocol.take(100))
                source.key?.let { addProperty("key", it) }
            })
        }
        return array.toString().takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_PLAN_BYTES }.orEmpty()
    }

    fun decodePlan(json: String): List<ChainStatisticsConfig.Source>? {
        if (json.isEmpty() || json.toByteArray(Charsets.UTF_8).size > MAX_PLAN_BYTES) return null
        return runCatching {
            val array = JsonParser.parseString(json).asJsonArray
            if (array.size() !in 1..MAX_COUNTERS) return null
            val keys = hashSetOf<String>()
            array.map { element ->
                val obj = element.asJsonObject
                val kind = ChainStatisticsConfig.Kind.valueOf(obj.get("kind").asString)
                val key = obj.get("key")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                val prefix = when (kind) {
                    ChainStatisticsConfig.Kind.ROUTED_PAYLOAD -> "route:"
                    ChainStatisticsConfig.Kind.EXTERNAL_MAPPING -> "inbound:"
                    ChainStatisticsConfig.Kind.WIREGUARD_DATAGRAM -> "detour:"
                    ChainStatisticsConfig.Kind.WIREGUARD_PEER -> "wg-peer:"
                    ChainStatisticsConfig.Kind.UNAVAILABLE -> null
                }
                if (prefix == null) {
                    if (obj.has("key")) return null
                } else if (key == null || !key.startsWith(prefix) || key.length <= prefix.length ||
                    key.toByteArray(Charsets.UTF_8).size > 512 || !keys.add(key)) return null
                ChainStatisticsConfig.Source(kind, key)
            }
        }.getOrNull()
    }

    fun decodeLabels(json: String, count: Int): List<HopLabel>? {
        if (count !in 1..MAX_COUNTERS || json.toByteArray(Charsets.UTF_8).size > MAX_PLAN_BYTES) return null
        return runCatching {
            val array = JsonParser.parseString(json).asJsonArray
            if (array.size() != count) return null
            array.map { element ->
                val obj = element.asJsonObject
                fun field(key: String, max: Int): String =
                    obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                        ?.asString?.take(max).orEmpty()
                HopLabel(field("name", 200), field("protocol", 100))
            }
        }.getOrNull()
    }

    private fun nonNegativeLong(value: Any?): Long? = when (value) {
        is Int -> value.toLong().takeIf { it >= 0 }
        is Long -> value.takeIf { it >= 0 }
        else -> null
    }

    fun decodeCounters(json: String, expected: Set<String>): Map<String, Bytes>? {
        if (json.length > MAX_RESPONSE_CHARS) return null
        return runCatching { decodeCounters(JSONObject(json), expected) }.getOrNull()
    }

    // The authenticated control client has already parsed the response. Avoid
    // serializing the entire registry and parsing it again on the UI thread.
    fun decodeCounters(root: JSONObject, expected: Set<String>): Map<String, Bytes>? {
        if (expected.size > MAX_COUNTERS || nonNegativeLong(root.opt("version")) != 1L) return null
        val counters = root.optJSONObject("counters") ?: return null
        if (counters.length() > MAX_COUNTERS) return null
        return expected.mapNotNull { key ->
            val entry = counters.optJSONObject(key) ?: return@mapNotNull null
            val rx = nonNegativeLong(entry.opt("rx")) ?: return@mapNotNull null
            val tx = nonNegativeLong(entry.opt("tx")) ?: return@mapNotNull null
            key to Bytes(rx, tx)
        }.toMap()
    }
}
