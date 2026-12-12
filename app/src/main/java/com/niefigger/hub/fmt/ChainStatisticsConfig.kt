package com.niefigger.hub.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Counter sources are deliberately not interchangeable: payload at the exit
 * and bytes forwarded to an upstream hop have different semantics.
 */
internal object ChainStatisticsConfig {
    private const val MAX_COUNTERS = 1024

    enum class Kind { ROUTED_PAYLOAD, EXTERNAL_MAPPING, WIREGUARD_DATAGRAM, WIREGUARD_PEER, UNAVAILABLE }

    data class Source(val kind: Kind, val key: String? = null)

    data class Plan(
        val routes: Set<String>,
        val mappings: Map<String, String>,
        val wireGuardBoundaries: Map<String, String> = emptyMap(),
        val wireGuardPeers: Set<String> = emptySet(),
    ) {
        // Map a boundary to the hop carrying that traffic, not the hop
        // opening its transport. Generic TCP/UDP wrappers are not enabled:
        // QUIC, Vision and multiplex may depend on concrete connection interfaces.
        fun source(chain: ChainTrafficMapping, index: Int): Source {
            val hop = chain.hops.getOrNull(index) ?: return Source(Kind.UNAVAILABLE)
            if (index == chain.hops.lastIndex) {
                return if (chain.entryTag in routes && !hop.sharedOutbound)
                    Source(Kind.ROUTED_PAYLOAD, "route:" + chain.entryTag)
                else Source(Kind.UNAVAILABLE)
            }
            val downstream = chain.hops[index + 1]
            val link = downstream.linkToIngress
            val inbound = link?.mappingInboundTag
            if (inbound != null && !downstream.sharedOutbound && link.ingressTag == hop.outboundTag &&
                mappings[inbound] == hop.outboundTag)
                return Source(Kind.EXTERNAL_MAPPING, "inbound:" + inbound)
            if (link != null && !link.externalMapping && link.ingressTag == hop.outboundTag &&
                !downstream.sharedOutbound && wireGuardBoundaries[downstream.outboundTag] == hop.outboundTag)
                return Source(Kind.WIREGUARD_DATAGRAM, "detour:" + downstream.outboundTag)
            if (!hop.sharedOutbound && hop.outboundTag in wireGuardPeers)
                return Source(Kind.WIREGUARD_PEER, "wg-peer:" + hop.outboundTag)
            return Source(Kind.UNAVAILABLE)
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
                    ?.let { Triple(it.first, it.second, hop.sharedOutbound) }
            }
        }.groupBy { it.first }
        val mappings = linkedMapOf<String, String>()
        for ((inbound, values) in links) {
            if (routes.size + mappings.size >= MAX_COUNTERS) break
            // No ambiguous mapping is exposed as a chain-exclusive counter.
            val link = values.singleOrNull() ?: continue
            // The same plugin outbound may also belong to an ineligible path
            // omitted from this plan. Its mapping is not chain-exclusive.
            if (link.third) continue
            mappings[inbound] = link.second
        }
        return Plan(routes, mappings)
    }

    /**
     * Only the exact generated WireGuard endpoint can use the ClientBind
     * counter. No protocol name heuristics and no generic detour wrapping.
     * Explicit runtime opt-in after native CI; keep the low-level planner opt-in.
     */
    fun wireGuardPlan(base: Plan, chains: Map<Long, ChainTrafficMapping>, config: JsonObject,
                      enabled: Boolean = false): Plan {
        if (!enabled) return base
        val endpoints = config.getAsJsonArray("endpoints")?.mapNotNull {
            it.takeIf { item -> item.isJsonObject }?.asJsonObject
        }.orEmpty().groupBy { it.get("tag")?.asString }
        val uses = chains.values.flatMap { it.hops }.groupingBy { it.outboundTag }.eachCount()
        val boundaries = linkedMapOf<String, String>()
        for (chain in chains.values.sortedBy { it.profileId }) {
            for (hop in chain.hops) {
                if (base.routes.size + base.mappings.size + boundaries.size >= MAX_COUNTERS) break
                val link = hop.linkToIngress ?: continue
                if (hop.external || hop.sharedOutbound || link.externalMapping ||
                    uses[hop.outboundTag] != 1 || !validKey("detour:" + hop.outboundTag)) continue
                val endpoint = endpoints[hop.outboundTag]?.singleOrNull() ?: continue
                if (endpoint.get("type")?.asString != "wireguard" ||
                    endpoint.get("detour")?.asString != link.ingressTag ||
                    endpoint.has("nf_chain_counter")) continue
                boundaries[hop.outboundTag] = link.ingressTag
            }
        }
        return base.copy(wireGuardBoundaries = boundaries)
    }

    /** Read a WG endpoint's existing peer counters only if no more precise
     * boundary counter exists for this hop. Shared endpoints are never claimed. */
    private fun wireGuardPeerPlan(base: Plan, chains: Map<Long, ChainTrafficMapping>,
                                  config: JsonObject): Plan {
        val endpoints = config.getAsJsonArray("endpoints")?.mapNotNull {
            it.takeIf { item -> item.isJsonObject }?.asJsonObject
        }.orEmpty().groupBy { it.get("tag")?.asString }
        val uses = chains.values.flatMap { it.hops }.groupingBy { it.outboundTag }.eachCount()
        val peers = linkedSetOf<String>()
        for (chain in chains.values.sortedBy { it.profileId }) {
            for ((index, hop) in chain.hops.withIndex()) {
                if (base.routes.size + base.mappings.size + base.wireGuardBoundaries.size + peers.size >= MAX_COUNTERS) break
                if (index == chain.hops.lastIndex || hop.external || hop.sharedOutbound ||
                    uses[hop.outboundTag] != 1 || !validKey("wg-peer:" + hop.outboundTag) ||
                    base.source(chain, index).kind != Kind.UNAVAILABLE) continue
                val endpoint = endpoints[hop.outboundTag]?.singleOrNull() ?: continue
                if (endpoint.get("type")?.asString != "wireguard" ||
                    endpoint.get("detour")?.asString.orEmpty() != hop.linkToIngress?.ingressTag.orEmpty() ||
                    endpoint.has("nf_chain_peer_counter")) continue
                peers += hop.outboundTag
            }
        }
        return base.copy(wireGuardPeers = peers)
    }

    data class Prepared(val config: String, val plan: Plan)

    /** Production session entry point for the reviewed bundled core only. */
    fun prepareRuntime(config: String, chains: Map<Long, ChainTrafficMapping>, bundled: Boolean): String =
        prepareRuntimeSession(config, chains, bundled).config

    fun prepareRuntimeSession(config: String, chains: Map<Long, ChainTrafficMapping>, bundled: Boolean,
                              logicalRoutes: Set<String> = emptySet()): Prepared {
        val prepared = prepareWithPlan(config, chains, bundled, enableWireGuardBoundaries = bundled)
        if (logicalRoutes.isEmpty() || !bundled) return prepared
        val root = JsonParser.parseString(prepared.config).asJsonObject
        val api = root.getAsJsonObject("experimental").getAsJsonObject("clash_api")
        require(api.get("external_controller").asString == "127.0.0.1:9090" && api.get("secret").asString.isNotBlank())
        val plan = prepared.plan
        val routes = plan.routes + logicalRoutes
        require(routes.size + plan.mappings.size + plan.wireGuardBoundaries.size + plan.wireGuardPeers.size <= MAX_COUNTERS)
        require(logicalRoutes.all { validKey("route:" + it) })
        api.add("nf_chain_routes", JsonArray().apply { routes.forEach { add(it) } })
        return Prepared(root.toString(), plan.copy(routes = routes))
    }

    /** Runtime-only extension. Never send private options to an installed
     * or external ROOT core, or leak them to portable exports.
     */
    fun prepare(config: String, chains: Map<Long, ChainTrafficMapping>, bundled: Boolean,
                enableWireGuardBoundaries: Boolean = false): String =
        prepareWithPlan(config, chains, bundled, enableWireGuardBoundaries).config

    private fun prepareWithPlan(config: String, chains: Map<Long, ChainTrafficMapping>, bundled: Boolean,
                                enableWireGuardBoundaries: Boolean): Prepared {
        val unchanged = Prepared(config, Plan(emptySet(), emptyMap()))
        if (!bundled || chains.isEmpty()) return unchanged
        return runCatching {
            val root = JsonParser.parseString(config).asJsonObject
            val boundaryPlan = wireGuardPlan(plan(chains), chains, root, enableWireGuardBoundaries)
            val plan = if (enableWireGuardBoundaries) wireGuardPeerPlan(boundaryPlan, chains, root) else boundaryPlan
            if (plan.routes.isEmpty() && plan.mappings.isEmpty() && plan.wireGuardBoundaries.isEmpty() &&
                plan.wireGuardPeers.isEmpty()) return unchanged
            val api = root.getAsJsonObject("experimental")?.getAsJsonObject("clash_api")
                ?: return unchanged
            val secret = api.get("secret")
            if (secret == null || !secret.isJsonPrimitive || !secret.asJsonPrimitive.isString ||
                secret.asString.isBlank() || api.get("external_controller")?.asString != "127.0.0.1:9090")
                return unchanged
            if (plan.routes.isNotEmpty()) api.add("nf_chain_routes", JsonArray().apply {
                plan.routes.forEach { add(it) }
            })
            if (plan.mappings.isNotEmpty()) api.add("nf_chain_mappings", JsonObject().apply {
                plan.mappings.forEach { (inbound, target) -> addProperty(inbound, target) }
            })
            if (plan.wireGuardBoundaries.isNotEmpty() || plan.wireGuardPeers.isNotEmpty()) {
                root.getAsJsonArray("endpoints").forEach { element ->
                    if (element.isJsonObject) {
                        val endpoint = element.asJsonObject
                        val tag = endpoint.get("tag")?.asString
                        if (tag != null && tag in plan.wireGuardBoundaries)
                            endpoint.addProperty("nf_chain_counter", "detour:" + tag)
                        if (tag != null && tag in plan.wireGuardPeers)
                            endpoint.addProperty("nf_chain_peer_counter", "wg-peer:" + tag)
                    }
                }
            }
            Prepared(root.toString(), plan)
        }.getOrDefault(unchanged)
    }
}
