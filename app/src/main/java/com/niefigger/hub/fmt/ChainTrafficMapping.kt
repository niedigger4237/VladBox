package com.niefigger.hub.fmt

import com.google.gson.JsonObject

/** Generated session topology, not counters or stored profile credentials.
 * Physical order is device -> ingress -> ... -> exit -> destination.
 */
data class ChainTrafficMapping(
    val profileId: Long,
    val entryTag: String,
    val hops: List<ChainTrafficHop>,
)

data class ChainTrafficHop(
    val position: Int,
    val profileId: Long,
    val outboundTag: String,
    val name: String,
    val protocol: String,
    val external: Boolean,
    val sharedOutbound: Boolean,
    val linkToIngress: ChainTrafficLink?,
)

data class ChainTrafficLink(
    val ingressTag: String,
    val mappingInboundTag: String? = null,
) {
    // A null mapping inbound denotes a native detour. A non-null value denotes
    // an external plugin's loopback inbound routed to the preceding hop.
    val externalMapping: Boolean get() = mappingInboundTag != null
}

internal object ChainTrafficMappingPolicy {
    data class DialHop(
        val profileId: Long,
        val tag: String,
        val name: String,
        val protocol: String,
        val external: Boolean,
        val linkToIngress: ChainTrafficLink? = null,
    )

    data class Draft(
        val profileId: Long,
        val entryTag: String,
        val dialOrder: List<DialHop>,
        val isChain: Boolean,
        val eligible: Boolean,
    )

    /** Link the preceding dial hop before capturing the next one's metadata. */
    fun recordHop(
        dialHops: MutableList<DialHop>, index: Int, tagOut: String,
        pastInboundTag: () -> String, next: () -> DialHop,
    ) {
        if (index > 0) {
            val previous = dialHops.last()
            dialHops[dialHops.lastIndex] = previous.copy(
                linkToIngress = ChainTrafficLink(tagOut,
                    if (previous.external) pastInboundTag() else null))
        }
        dialHops += next()
    }

    /** Count all generated paths, including single-hop and ineligible paths.
     * An outbound reused by multiple paths is never a chain-exclusive counter.
     * The final JSON is authoritative; omit uncertain maps without changing routing.
     */
    fun finish(drafts: List<Draft>, config: JsonObject): Map<Long, ChainTrafficMapping> {
        if (drafts.none { it.isChain && it.eligible }) return emptyMap()
        val references = drafts.flatMap { draft -> draft.dialOrder.map { it.tag } }
            .groupingBy { it }.eachCount()
        val nodes = (objects(config, "outbounds") + objects(config, "endpoints"))
            .groupBy { string(it, "tag") }
        val inbounds = objects(config, "inbounds").groupBy { string(it, "tag") }
        val rules = config.get("route")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.let { objects(it, "rules") }.orEmpty()
        return drafts.mapNotNull { draft ->
            if (!draft.isChain || !draft.eligible || draft.dialOrder.isEmpty() ||
                draft.entryTag != draft.dialOrder.first().tag) return@mapNotNull null
            val physical = draft.dialOrder.asReversed()
            val valid = physical.withIndex().all { (index, hop) ->
                val node = nodes[hop.tag]?.singleOrNull() ?: return@all false
                val link = hop.linkToIngress
                if (index == 0) link == null && string(node, "detour").isNullOrEmpty()
                else if (link == null || link.ingressTag != physical[index - 1].tag) false
                else if (!link.externalMapping) !hop.external && string(node, "detour") == link.ingressTag
                else {
                    val inbound = inbounds[link.mappingInboundTag]?.singleOrNull()
                    hop.external && string(node, "type") == "socks" &&
                        string(node, "detour").isNullOrEmpty() &&
                        inbound != null && string(inbound, "type") == "direct" &&
                        rules.any { rule ->
                            string(rule, "outbound") == link.ingressTag &&
                                (string(rule, "action") ?: "route") == "route" &&
                                inboundMatches(rule, link.mappingInboundTag!!)
                        }
                }
            }
            if (!valid) return@mapNotNull null
            draft.profileId to ChainTrafficMapping(draft.profileId, draft.entryTag,
                physical.mapIndexed { index, hop ->
                    ChainTrafficHop(index + 1, hop.profileId, hop.tag, hop.name, hop.protocol,
                        hop.external, (references[hop.tag] ?: 0) > 1, hop.linkToIngress)
                })
        }.toMap()
    }

    private fun objects(parent: JsonObject, key: String): List<JsonObject> =
        parent.get(key)?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { it.takeIf { item -> item.isJsonObject }?.asJsonObject }.orEmpty()

    private fun string(parent: JsonObject, key: String): String? =
        parent.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun inboundMatches(rule: JsonObject, tag: String): Boolean {
        val value = rule.get("inbound") ?: return false
        return if (value.isJsonArray) value.asJsonArray.any {
            it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString == tag
        } else value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString == tag
    }
}
