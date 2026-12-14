package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.internal.only
import com.niefigger.hub.fmt.v2ray.XrayBalancerPlan
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import org.json.JSONArray
import com.niefigger.hub.fmt.internal.DefinitionProblem
import org.json.JSONObject

/**
 * Prepare a self-contained profile definition, without admitting it
 * to the database or runtime. Reuse the existing managed outbound importer
 * for validation. Provider routes, DNS and inbounds never enter the definition.
 * The source fallback tag is metadata only; the effective policy is fail closed.
 */
internal object XrayAutoSelectDefinition {
    /** One response shares the same limits across all independent documents. */
    private class Budget(val validated: () -> Unit = {}) {
        var members = 4096
        var definitionBytes = AutoSelectBean.MAX_DEFINITION_LENGTH * 2
        var documents = 1024
        var profiles = 4096
    }

    /** Only the staged import path may return definitions for internal use. */
    fun parseExplicit(value: Any, fileName: String = "", validated: () -> Unit = {}): List<com.niefigger.hub.fmt.AbstractBean> =
        AutoSelectValidator.checked { parseExplicit(value, fileName, Budget(validated)) }

    private fun parseExplicit(value: Any, fileName: String, budget: Budget): List<com.niefigger.hub.fmt.AbstractBean> {
        if (value is JSONArray && XrayBalancerPlan.hasDefinitions(value)) {
            if (value.length() !in 1..1024) DefinitionProblem.LIMIT_EXCEEDED.reject()
            return (0 until value.length()).flatMap { index ->
                parseExplicit(value.get(index), if (value.length() == 1) fileName else "", budget)
            }
        }
        budget.documents -= if (value is JSONArray) value.length() else 1
        if (budget.documents < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
        val beans = if (XrayBalancerPlan.hasDefinitions(value)) {
            require(value is JSONObject)
            prepare(value, fileName, budget).also {
                require(it.isNotEmpty()) { "Missing Xray balancer definitions" }
            }
        } else {
            require(XrayJsonImport.recognizes(value))
            XrayJsonImport.parse(value, fileName)
        }
        budget.profiles -= beans.size
        if (budget.profiles < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
        return beans
    }

    fun prepare(config: JSONObject, fileName: String = ""): List<AutoSelectBean> =
        prepare(config, fileName, Budget())

    private fun prepare(config: JSONObject, fileName: String, budget: Budget): List<AutoSelectBean> = AutoSelectValidator.checked {
        val plan = XrayBalancerPlan.parse(config)
        if (plan.groups.isEmpty()) return@checked emptyList()
        val outbounds = config.getJSONArray("outbounds")
        val definitions = config.getJSONObject("routing").getJSONArray("balancers")
        val monitorKey = when (plan.monitorKind) {
            XrayBalancerPlan.MonitorKind.NONE -> null
            XrayBalancerPlan.MonitorKind.OBSERVATORY -> "observatory"
            XrayBalancerPlan.MonitorKind.BURST -> "burstObservatory"
        }
        if (monitorKey != null && plan.groups.none { it.monitorCoverageComplete }) DefinitionProblem.INCOMPLETE_MONITOR_COVERAGE.reject()
        val sourceName = com.niefigger.hub.fmt.ProfileJsonNames.metadata(config)?.trim()
            ?: fileName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("(?i)\\.json$"), "").trim()
        budget.members -= plan.groups.sumOf { it.memberIndices.size }
        if (budget.members < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
        plan.groups.mapIndexed { index, group ->
            definitions.getJSONObject(index).only("tag", "selector", "strategy", "fallbackTag")
            if (group.ruleIndices.isEmpty()) DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
            if (group.strategy in setOf("leastPing", "leastLoad")) {
                if (!group.monitorCoverageComplete) DefinitionProblem.INCOMPLETE_MONITOR_COVERAGE.reject()
            }
            val members = JSONArray()
            val observedTags = JSONArray()
            for (memberIndex in group.memberIndices) {
                val outbound = outbounds.getJSONObject(memberIndex)
                members.put(outbound)
                if (memberIndex in plan.observedIndices) observedTags.put(outbound.getString("tag"))
            }
            // A document-level Observatory may target only a different group. A
            // disjoint random/roundRobin group has no probes. Partial coverage
            // remains invalid because the native observer covers every member.
            val monitored = observedTags.length() > 0
            if (monitored && !group.monitorCoverageComplete) DefinitionProblem.INCOMPLETE_MONITOR_COVERAGE.reject()
            val strategy = definitions.getJSONObject(index).optJSONObject("strategy")
                ?.let { JSONObject(it.toString()) } ?: JSONObject()
            strategy.put("type", group.strategy)
            val definition = JSONObject()
                .put("version", 1)
                .put("tag", group.tag)
                .put("members", members)
                .put("strategy", strategy)
                .put("monitorKind", if (monitored) plan.monitorKind.name else "NONE")
                .put("observedTags", observedTags)
                .put("fallbackPolicy", "fail-closed")
            if (monitorKey != null && monitored) {
                val monitor = JSONObject(config.getJSONObject(monitorKey).toString())
                monitor.remove("subjectSelector")
                definition.put("monitorSettings", if (monitorKey == "observatory")
                    com.niefigger.hub.fmt.internal.AutoSelectSettings.normalizeProbe(monitor) else monitor)
            }
            group.fallbackIndex?.let {
                definition.put("sourceFallbackTag", outbounds.getJSONObject(it).getString("tag"))
            }
            val encoded = definition.toString()
            budget.definitionBytes -= encoded.toByteArray().size
            if (budget.definitionBytes < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
            AutoSelectBean().apply {
                initializeDefaultValues()
                originalDocumentName = com.niefigger.hub.fmt.ProfileJsonNames.metadata(config)
                name = when {
                    sourceName.isBlank() -> group.tag
                    plan.groups.size == 1 -> sourceName
                    else -> "$sourceName — ${group.tag}"
                }
                this.definition = encoded
                AutoSelectValidator.validate(this)
                budget.validated()
            }
        }
    }
}
