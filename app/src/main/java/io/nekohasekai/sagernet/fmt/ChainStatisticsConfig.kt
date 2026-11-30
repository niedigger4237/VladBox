package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Counter sources are deliberately not interchangeable: payload at the exit
 * and bytes forwarded to an upstream hop have different semantics.
 */
internal object ChainStatisticsConfig {
    private const val MAX_COUNTERS = 1024

    enum class Kind { ROUTED_PAYLOAD, EXTERNAL_MAPPING, UNAVAILABLE }

    data class Source(val kind: Kind, val key: String? = null)

    data class Plan(
        val routes: Set<String>,
        val mappings: Map<String, String>,
    ) {
        // Map a boundary to the hop carrying that traffic, not the hop
        // opening its transport. A native detour remains unavailable until
        // transparent TCP/UDP wrapping has passed integration tests.
        fun source(chain: ChainTrafficMapping, index: Int): Source {
            val hop = chain.hops.getOrNull(index) ?: return Source(Kind.UNAVAILABLE)
            if (index == chain.hops.lastIndex) {
                return if (chain.entryTag in routes && !hop.sharedOutbound)
                    Source(Kind.ROUTED_PAYLOAD, "route:" + chain.entryTag)
                else Source(Kind.UNAVAILABLE)
            }
            val link = chain.hops[index + 1].linkToIngress
            val inbound = link?.mappingInboundTag
            return if (inbound != null && link.ingressTag == hop.outboundTag &&
                mappings[inbound] == hop.outboundTag)
                Source(Kind.EXTERNAL_MAPPING, "inbound:" + inbound)
            else Source(Kind.UNAVAILABLE)
        }
    }

    private fun validKey(key: String): Boolean =
        key.isNotBlank() && key.toByteArray(Charsets.UTF_8).size <= 512

    fun plan(chains: Map<Long, ChainTrafficMapping>): Plan {
        if (chains.isEmpty()) return Plan(emptySet(), emptyMap())
        val candidates = chains.values.sortedBy { it.profileId }
        val exitCounts = candidates.groupingBy { it.entryTag }.eachCount()
        val routes = linkedSetOf<String>()
        for (chain in candidates) {
            val exit = chain.hops.lastOrNull() ?: continue
            if (exit.outboundTag != chain.entryTag || exit.sharedOutbound ||
                exitCounts[chain.entryTag] != 1 || !validKey("route:" + chain.entryTag)) continue
            if (routes.size >= MAX_COUNTERS) break
            routes += chain.entryTag
        }
        val links = candidates.flatMap { chain ->
            chain.hops.mapNotNull { hop ->
                val link = hop.linkToIngress ?: return@mapNotNull null
                val inbound = link.mappingInboundTag ?: return@mapNotNull null
                (inbound to link.ingressTag).takeIf { validKey("inbound:" + inbound) && link.ingressTag.isNotBlank() }
            }
        }.groupBy { it.first }
        val mappings = linkedMapOf<String, String>()
        for ((inbound, values) in links) {
            if (routes.size + mappings.size >= MAX_COUNTERS) break
            // No ambiguous mapping is exposed as a chain-exclusive counter.
            val link = values.singleOrNull() ?: continue
            mappings[inbound] = link.second
        }
        return Plan(routes, mappings)
    }

    /** Runtime-only extension. Never send private options to an installed
     * or external ROOT core, or leak them to portable exports.
     */
    fun prepare(config: String, chains: Map<Long, ChainTrafficMapping>, bundled: Boolean): String {
        if (!bundled || chains.isEmpty()) return config
        val plan = plan(chains)
        if (plan.routes.isEmpty() && plan.mappings.isEmpty()) return config
        return runCatching {
            val root = JsonParser.parseString(config).asJsonObject
            val api = root.getAsJsonObject("experimental")?.getAsJsonObject("clash_api")
                ?: return config
            val secret = api.get("secret")
            if (secret == null || !secret.isJsonPrimitive || !secret.asJsonPrimitive.isString ||
                secret.asString.isBlank() || api.get("external_controller")?.asString != "127.0.0.1:9090")
                return config
            if (plan.routes.isNotEmpty()) api.add("nf_chain_routes", JsonArray().apply {
                plan.routes.forEach { add(it) }
            })
            if (plan.mappings.isNotEmpty()) api.add("nf_chain_mappings", JsonObject().apply {
                plan.mappings.forEach { (inbound, target) -> addProperty(inbound, target) }
            })
            root.toString()
        }.getOrDefault(config)
    }
}
