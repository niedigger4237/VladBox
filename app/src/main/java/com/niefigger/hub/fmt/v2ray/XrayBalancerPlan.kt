package com.niefigger.hub.fmt.v2ray

import org.json.JSONArray
import com.niefigger.hub.fmt.internal.DefinitionProblem
import org.json.JSONObject

/**
 * Read-only structural model. Indices are local to one Xray config, not
 * managed profile IDs. This does not execute routing or monitoring.
 */
internal object XrayBalancerPlan {
    private const val LIMIT = 1024
    internal val supportedStrategies = setOf("random", "roundRobin", "leastPing", "leastLoad")

    enum class MonitorKind { NONE, OBSERVATORY, BURST }
    data class Group(
        val tag: String,
        val strategy: String,
        val memberIndices: List<Int>,
        val fallbackIndex: Int?,
        val ruleIndices: List<Int>,
        val monitorCoverageComplete: Boolean,
    )
    data class Plan(
        val groups: List<Group>,
        val monitorKind: MonitorKind,
        val observedIndices: List<Int>,
    )

    private fun objects(parent: JSONObject, key: String): List<JSONObject> {
        if (!parent.has(key)) return emptyList()
        val array = parent.optJSONArray(key) ?: error("Invalid Xray array")
        if (array.length() > LIMIT) DefinitionProblem.LIMIT_EXCEEDED.reject()
        return (0 until array.length()).map { array.optJSONObject(it) ?: error("Invalid Xray object") }
    }

    private fun optionalObject(parent: JSONObject, key: String): JSONObject? {
        if (!parent.has(key)) return null
        return parent.optJSONObject(key) ?: error("Invalid Xray object")
    }

    private fun text(parent: JSONObject, key: String, required: Boolean = false): String? {
        if (!parent.has(key)) {
            require(!required) { "Missing Xray field" }
            return null
        }
        val value = parent.opt(key) as? String ?: error("Invalid Xray text")
        require(value.length <= 512 && value.none { it.isISOControl() }) { "Invalid Xray text" }
        if (required) require(value.isNotBlank()) { "Missing Xray field" }
        return value
    }

    private fun prefixes(parent: JSONObject, key: String): List<String> {
        val array: JSONArray = parent.optJSONArray(key) ?: error("Missing Xray selector")
        require(array.length() in 1..LIMIT) { "Invalid Xray selector count" }
        return (0 until array.length()).map { index ->
            val value = array.opt(index) as? String ?: error("Invalid Xray selector")
            require(value.isNotBlank() && value.length <= 512 && value.none { it.isISOControl() })
            value
        }.distinct()
    }

    /** Detect explicit topology, including broken references, before flat import. */
    fun hasDefinitions(value: Any?): Boolean = when (value) {
        is JSONObject -> value.optJSONObject("routing")?.let { routing ->
            val groups = routing.optJSONArray("balancers")
            val rules = routing.optJSONArray("rules")
            (routing.has("balancers") && (groups == null || groups.length() > 0)) ||
                (routing.has("rules") && rules == null) ||
                (rules != null && (0 until rules.length()).any {
                    val rule = rules.optJSONObject(it)
                    rule == null || rule.has("balancerTag")
                })
        } ?: (value.has("routing") && value.has("outbounds"))
        is JSONArray -> (0 until value.length()).any { hasDefinitions(value.opt(it)) }
        else -> false
    }

    fun parse(config: JSONObject, inspect: Boolean = false): Plan {
        val routing = optionalObject(config, "routing") ?: return Plan(emptyList(), MonitorKind.NONE, emptyList())
        val definitions = objects(routing, "balancers")
        if (definitions.isEmpty()) return Plan(emptyList(), MonitorKind.NONE, emptyList())
        val outbounds = objects(config, "outbounds")
        require(outbounds.isNotEmpty()) { "No Xray outbounds" }
        val tags = outbounds.map { text(it, "tag")?.takeIf(String::isNotBlank) }
        val byTag = linkedMapOf<String, Int>()
        tags.forEachIndexed { index, tag ->
            if (tag != null) require(byTag.put(tag, index) == null) { "Duplicate Xray outbound tag" }
        }
        var remainingComparisons = 4 * LIMIT * LIMIT
        fun match(selectors: List<String>): List<Int> {
            remainingComparisons -= selectors.size * tags.size
            if (remainingComparisons < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
            return tags.mapIndexedNotNull { i, tag ->
                if (tag != null && selectors.any { tag.startsWith(it) }) i else null
            }
        }

        val ordinary = optionalObject(config, "observatory")
        val burst = optionalObject(config, "burstObservatory")
        if (ordinary != null && burst != null) DefinitionProblem.UNSUPPORTED_OBSERVER.reject()
        val monitor = when {
            ordinary != null -> MonitorKind.OBSERVATORY
            burst != null -> MonitorKind.BURST
            else -> MonitorKind.NONE
        }
        val observed = (ordinary ?: burst)?.let { match(prefixes(it, "subjectSelector")) }.orEmpty()
        val observedSet = observed.toSet()

        val groupTags = definitions.map { requireNotNull(text(it, "tag", true)) }
        require(groupTags.toSet().size == groupTags.size) { "Duplicate Xray balancer tag" }
        val references = linkedMapOf<String, MutableList<Int>>()
        for ((index, rule) in objects(routing, "rules").withIndex()) {
            val target = text(rule, "balancerTag")?.takeIf(String::isNotBlank) ?: continue
            if (target !in groupTags) DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
            require(text(rule, "outboundTag").isNullOrBlank()) { "Ambiguous Xray route target" }
            references.getOrPut(target) { mutableListOf() }.add(index)
        }
        val groups = definitions.mapIndexed { index, definition ->
            val tag = groupTags[index]
            val strategy = optionalObject(definition, "strategy")?.let { text(it, "type") }
                ?.takeIf(String::isNotBlank) ?: "random"
            if (!inspect && strategy !in supportedStrategies) DefinitionProblem.UNSUPPORTED_STRATEGY.reject()
            val members = match(prefixes(definition, "selector"))
            if (!inspect && members.isEmpty()) DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
            val fallback = text(definition, "fallbackTag")?.takeIf(String::isNotBlank)?.let {
                byTag[it] ?: DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
            }
            Group(tag, strategy, members, fallback, references[tag].orEmpty().toList(),
                members.all { it in observedSet })
        }
        return Plan(groups, monitor, observed)
    }
}
