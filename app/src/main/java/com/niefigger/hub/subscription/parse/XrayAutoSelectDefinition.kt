package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.internal.only
import com.niefigger.hub.fmt.v2ray.XrayBalancerPlan
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import org.json.JSONArray
import org.json.JSONObject

/**
 * Prepare a self-contained profile definition, without admitting it
 * to the database or runtime. Reuse the existing managed outbound importer
 * for validation. Provider routes, DNS and inbounds never enter the definition.
 * The source fallback tag is metadata only; the effective policy is fail closed.
 */
internal object XrayAutoSelectDefinition {
    /** Only the staged import path may return definitions for internal use. */
    fun parseExplicit(value: Any, fileName: String = ""): List<com.niefigger.hub.fmt.AbstractBean> {
        if (!XrayBalancerPlan.hasDefinitions(value)) return XrayJsonImport.parse(value, fileName)
        return when (value) {
            is JSONObject -> prepare(value, fileName).also {
                require(it.isNotEmpty()) { "Missing Xray balancer definitions" }
            }
            is JSONArray -> (0 until value.length()).flatMap { index ->
                parseExplicit(value.get(index), if (value.length() == 1) fileName else "")
            }
            else -> error("Invalid Xray balancing configuration")
        }
    }

    fun prepare(config: JSONObject, fileName: String = ""): List<AutoSelectBean> = AutoSelectValidator.checked {
        val plan = XrayBalancerPlan.parse(config)
        if (plan.groups.isEmpty()) return@checked emptyList()
        val outbounds = config.getJSONArray("outbounds")
        val definitions = config.getJSONObject("routing").getJSONArray("balancers")
        val monitorKey = when (plan.monitorKind) {
            XrayBalancerPlan.MonitorKind.NONE -> null
            XrayBalancerPlan.MonitorKind.OBSERVATORY -> "observatory"
            XrayBalancerPlan.MonitorKind.BURST -> "burstObservatory"
        }
        val sourceName = listOf("remarks", "name").firstNotNullOfOrNull {
            (config.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty)
        } ?: fileName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("(?i)\\.json$"), "").trim()
        require(plan.groups.sumOf { it.memberIndices.size } <= 4096)
        var remaining = AutoSelectBean.MAX_DEFINITION_LENGTH * 2
        plan.groups.mapIndexed { index, group ->
            definitions.getJSONObject(index).only("tag", "selector", "strategy", "fallbackTag")
            require(group.ruleIndices.isNotEmpty()) { "Unreferenced Xray balancer" }
            if (group.strategy in setOf("leastPing", "leastLoad")) {
                require(group.monitorCoverageComplete) { "Incomplete Xray balancer monitoring" }
            }
            val members = JSONArray()
            val observedTags = JSONArray()
            for (memberIndex in group.memberIndices) {
                val outbound = outbounds.getJSONObject(memberIndex)
                members.put(outbound)
                if (memberIndex in plan.observedIndices) observedTags.put(outbound.getString("tag"))
            }
            val strategy = definitions.getJSONObject(index).optJSONObject("strategy")
                ?.let { JSONObject(it.toString()) } ?: JSONObject()
            strategy.put("type", group.strategy)
            val definition = JSONObject()
                .put("version", 1)
                .put("tag", group.tag)
                .put("members", members)
                .put("strategy", strategy)
                .put("monitorKind", plan.monitorKind.name)
                .put("observedTags", observedTags)
                .put("fallbackPolicy", "fail-closed")
            if (monitorKey != null) {
                val monitor = JSONObject(config.getJSONObject(monitorKey).toString())
                monitor.remove("subjectSelector")
                definition.put("monitorSettings", monitor)
            }
            group.fallbackIndex?.let {
                definition.put("sourceFallbackTag", outbounds.getJSONObject(it).getString("tag"))
            }
            val encoded = definition.toString()
            remaining -= encoded.toByteArray().size
            require(remaining >= 0) { "Auto Select definition exceeds limit" }
            AutoSelectBean().apply {
                initializeDefaultValues()
                name = when {
                    sourceName.isBlank() -> group.tag
                    plan.groups.size == 1 -> sourceName
                    else -> "$sourceName — ${group.tag}"
                }
                this.definition = encoded
                AutoSelectValidator.validate(this)
            }
        }
    }
}
