package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.SingBoxOptions.RouteOptions
import com.niefigger.hub.SingBoxOptions.RuleSet
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.checkEmpty
import com.niefigger.hub.database.RuleEntity

/** Publish an accepted effective route and its local SRS and DNS entries in existing order. */
internal fun appendCompiledRouteRule(
    route: RouteOptions, userDNSRuleList: MutableList<DNSRule_DefaultOptions>,
    rule: RuleEntity, ruleObj: Rule_DefaultOptions, logicalMode: String,
    resolvedOutboundTag: String, pendingDnsRules: List<DNSRule_DefaultOptions>,
    registerRuleSets: (List<String>, MutableList<RuleSet>) -> Unit,
) {
    val ruleSets = mutableListOf<RuleSet>()
    if (logicalMode.isNotEmpty() || !ruleObj.checkEmpty()) {
        val actionPlan = RouteOutboundPolicy.action(resolvedOutboundTag)
        ruleObj.outbound = actionPlan.outbound
        ruleObj.action = actionPlan.action
        val compiledRule = if (logicalMode.isEmpty()) ruleObj else Rule_DefaultOptions().apply {
            _hack_config_map.putAll(LogicalRulePolicy.route(logicalMode, ruleObj.asMap()))
        }
        // Register only references in the effective rule, including
        // nested logical rules and custom prepend/append merges.
        try {
            val localTags = RouteCustomPolicy.localRuleSets(compiledRule.asMap())
            if (localTags.isNotEmpty()) registerRuleSets(localTags, ruleSets)
        } catch (e: Exception) {
            throw IllegalArgumentException("Routing rule ${rule.displayName()}: ${e.message}", e)
        }
        route.rules.add(compiledRule)
        route.rule_set.addAll(ruleSets)
        userDNSRuleList.addAll(pendingDnsRules.filterNot { it.checkEmpty() })
    }
}
