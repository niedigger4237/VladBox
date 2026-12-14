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
    private class Budget(val validated: () -> Unit = {}, val review: ProviderReview? = null) {
        var samples = 65536L
        var members = 4096
        var definitionBytes = AutoSelectBean.MAX_DEFINITION_LENGTH * 2
        var documents = 1024
        var profiles = 4096
    }

    /** Only the staged import path may return definitions for internal use. */
    fun parseExplicit(value: Any, fileName: String = "", validated: () -> Unit = {}): List<com.niefigger.hub.fmt.AbstractBean> =
        AutoSelectValidator.checked { parseExplicit(value, fileName, Budget(validated)) }

    suspend fun review(value: Any, fileName: String, decide: ReviewDecision): List<com.niefigger.hub.fmt.AbstractBean> {
        val report = ProviderReview()
        val parsed = try {
            AutoSelectValidator.checked { parseExplicit(value, fileName, Budget(review = report)) }
        } catch (error: IllegalArgumentException) {
            report.blocked = AutoSelectValidator.problem(error)
            // No second parse. Account for trailing definitions which never reached validation.
            if (report.blocked != DefinitionProblem.LIMIT_EXCEEDED) {
                var document = 0
                var index = 0
                fun markPending(node: Any?) {
                    if (node is JSONArray) {
                        for (i in 0 until node.length()) markPending(node.opt(i))
                        return
                    }
                    if (node !is JSONObject || document >= 1024) return
                    document++
                    val groups = node.optJSONObject("routing")?.optJSONArray("balancers") ?: return
                    for (i in 0 until minOf(groups.length(), 1024)) {
                        if (index++ < report.rows.size || report.rows.size >= 4096) continue
                        val group = groups.optJSONObject(i)
                        report.add(ProviderReview.Row(document, node.opt("remarks") as? String ?: "",
                            group?.opt("tag") as? String ?: "",
                            group?.optJSONObject("strategy")?.opt("type") as? String ?: "", 0,
                            ProviderReview.State.UNCHECKED, report.blocked), null)
                    }
                }
                markPending(value)
                report.documents = document
            }
            if (report.rows.isNotEmpty()) decide(report)
            throw error
        }
        return report.select(parsed, decide(report))
    }

    private fun parseExplicit(value: Any, fileName: String, budget: Budget): List<com.niefigger.hub.fmt.AbstractBean> {
        if (value is JSONArray && XrayBalancerPlan.hasDefinitions(value)) {
            if (value.length() !in 1..1024) DefinitionProblem.LIMIT_EXCEEDED.reject()
            return (0 until value.length()).flatMap { index ->
                parseExplicit(value.get(index), if (value.length() == 1) fileName else "", budget)
            }
        }
        val count = if (value is JSONArray) value.length() else 1
        budget.review?.let { it.documents += count }
        budget.documents -= count
        if (budget.documents < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
        if (XrayBalancerPlan.hasDefinitions(value)) {
            require(value is JSONObject)
            val size = value.optJSONObject("routing")?.optJSONArray("balancers")?.length() ?: 0
            budget.profiles -= size
            if (budget.profiles < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
            return prepare(value, fileName, budget).also {
                require(it.isNotEmpty() || budget.review != null && size > 0) { "Missing Xray balancer definitions" }
            }
        }
        require(XrayJsonImport.recognizes(value))
        val beans = XrayJsonImport.parse(value, fileName)
        budget.profiles -= beans.size
        budget.review?.let { it.physical += beans.size }
        if (budget.profiles < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
        return beans
    }

    fun prepare(config: JSONObject, fileName: String = ""): List<AutoSelectBean> =
        prepare(config, fileName, Budget())

    private fun prepare(config: JSONObject, fileName: String, budget: Budget): List<AutoSelectBean> = AutoSelectValidator.checked {
        val review = budget.review
        val plan = XrayBalancerPlan.parse(config, inspect = review != null)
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
        plan.groups.mapIndexedNotNull { index, group ->
            val label = when {
                sourceName.isBlank() -> group.tag
                plan.groups.size == 1 -> sourceName
                else -> "$sourceName — ${group.tag}"
            }
            fun record(bean: AutoSelectBean?, reason: DefinitionProblem? = null) {
                val state = when (reason) {
                    null -> ProviderReview.State.READY
                    DefinitionProblem.INVALID_MEMBER_REFERENCE -> ProviderReview.State.DEPENDENCY
                    else -> ProviderReview.State.INCOMPATIBLE
                }
                review?.add(ProviderReview.Row(review.documents, label, group.tag, group.strategy,
                    group.memberIndices.size, state, reason), bean)
            }
            definitions.getJSONObject(index).only("tag", "selector", "strategy", "fallbackTag")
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
            if (monitored && plan.monitorKind == XrayBalancerPlan.MonitorKind.BURST) {
                val n = config.getJSONObject("burstObservatory").optJSONObject("pingConfig")?.optLong("sampling", 10L) ?: 10L
                if (n !in 1L..1024L) DefinitionProblem.LIMIT_EXCEEDED.reject()
                budget.samples -= n * members.length()
                if (budget.samples < 0) DefinitionProblem.LIMIT_EXCEEDED.reject()
            }
            try {
                if (group.memberIndices.isEmpty()) DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
                if (review != null) {
                    val control = config.optJSONObject("burstObservatory")?.optJSONObject("pingConfig")
                        ?.opt("connectivityOutbound") as? String
                    if (monitored && control != null && group.memberIndices.none {
                            outbounds.getJSONObject(it).opt("tag") == control
                        }) DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
                    for (i in group.memberIndices) {
                        val node = outbounds.getJSONObject(i)
                        if (node.has("proxySettings") || node.has("detour") ||
                            node.optJSONObject("streamSettings")?.optJSONObject("sockopt")?.has("dialerProxy") == true ||
                            node.opt("protocol") in setOf("freedom", "blackhole", "loopback", "dns"))
                            DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
                    }
                    group.fallbackIndex?.let {
                        val fallback = outbounds.getJSONObject(it)
                        if (fallback.opt("protocol") !in setOf("freedom", "blackhole") ||
                            fallback.has("proxySettings") || fallback.has("detour") || fallback.has("streamSettings"))
                            DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
                    }
                }
                if (group.strategy !in XrayBalancerPlan.supportedStrategies) DefinitionProblem.UNSUPPORTED_STRATEGY.reject()
                if (monitored && !group.monitorCoverageComplete) DefinitionProblem.INCOMPLETE_MONITOR_COVERAGE.reject()
                if (group.ruleIndices.isEmpty()) DefinitionProblem.INVALID_MEMBER_REFERENCE.reject()
                if (group.strategy in setOf("leastPing", "leastLoad")) {
                    if (!group.monitorCoverageComplete) DefinitionProblem.INCOMPLETE_MONITOR_COVERAGE.reject()
                }
                AutoSelectBean().apply {
                    initializeDefaultValues()
                    originalDocumentName = com.niefigger.hub.fmt.ProfileJsonNames.metadata(config)
                    name = label
                    this.definition = encoded
                    AutoSelectValidator.validate(this)
                    budget.validated()
                    record(this)
                }
            } catch (error: IllegalArgumentException) {
                val problem = AutoSelectValidator.problem(error)
                if (review == null || problem in setOf(DefinitionProblem.LIMIT_EXCEEDED,
                        DefinitionProblem.INVALID_DEFINITION, DefinitionProblem.FORMAT_MISMATCH)) throw error
                record(null, problem)
                null
            }
        }
    }
}
