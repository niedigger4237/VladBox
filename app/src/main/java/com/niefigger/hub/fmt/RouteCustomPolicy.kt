package com.niefigger.hub.fmt

import com.niefigger.hub.config.routing.RouteConditionValidation
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.makeSingBoxRule

/** Inspect the effective rule, after the same merge used by the serializer.
 * App-managed geoip/geosite tags are local assets; other tags are resolved by
 * ManagedConfigReferences against the final global configuration. */
internal object RouteCustomPolicy {
    fun clean(config: String): String =
        RouteDnsChoice.clean(LogicalRulePolicy.clean(config))

    fun localRuleSets(effective: Map<String, *>): List<String> {
        val result = linkedSetOf<String>()
        fun visit(rule: JsonObject, depth: Int) {
            require(depth <= 32) { "Routing rule nesting exceeds 32 levels" }
            require(!rule.has(RouteDnsChoice.KEY) && !rule.has("_nf_match_mode")) {
                "App routing metadata is not valid inside a core rule"
            }
            rule.get("rule_set")?.takeUnless { it.isJsonNull }?.let { value ->
                val entries = if (value.isJsonArray) value.asJsonArray.toList() else listOf(value)
                for (entry in entries) {
                    require(entry.isJsonPrimitive && entry.asJsonPrimitive.isString &&
                        entry.asString.isNotBlank()) { "Invalid rule_set tag" }
                    val tag = entry.asString
                    if (tag.startsWith("geoip:") || tag.startsWith("geosite:")) {
                        require(tag.substringAfter(':').matches(Regex("[A-Za-z0-9._!-]+"))) {
                            "Invalid local SRS selector"
                        }
                        result.add(tag)
                    }
                }
            }
            rule.get("rules")?.takeUnless { it.isJsonNull }?.let { children ->
                require(children.isJsonArray && children.asJsonArray.all { it.isJsonObject }) {
                    "Routing rule children must be an array of objects"
                }
                children.asJsonArray.forEach { visit(it.asJsonObject, depth + 1) }
            }
        }
        visit(Gson().toJsonTree(effective).asJsonObject, 0)
        return result.toList()
    }

    fun editorLocalRuleSets(conditions: RouteConditionValidation.Conditions, config: String): List<String> {
        val options = Rule_DefaultOptions().apply {
            if (conditions.domains.isNotEmpty()) makeSingBoxRule(conditions.domains, false)
            if (conditions.destinationIps.isNotEmpty()) makeSingBoxRule(conditions.destinationIps, true)
            _hack_custom_config = clean(config)
        }
        return localRuleSets(options.asMap())
    }
}
