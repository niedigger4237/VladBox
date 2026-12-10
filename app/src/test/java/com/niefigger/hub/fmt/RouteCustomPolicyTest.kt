package com.niefigger.hub.fmt

import com.niefigger.hub.config.routing.RouteConditionValidation
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.makeSingBoxRule
import org.junit.Assert.*
import org.junit.Test

class RouteCustomPolicyTest {
    @Test fun effectiveSrsReplacementAndNestedReferences() {
        val conditions = RouteConditionValidation.parse("geosite:old", "geoip:private", "", "", "")
        val config = """{"rule_set":["geosite:new"],"rules":[{"rule_set":"geoip:ru"},{"rules":[{"rule_set":["external-tag","geosite:new","geosite:vk"]}]}]}"""
        assertEquals(listOf("geosite:new", "geoip:ru", "geosite:vk"),
            RouteCustomPolicy.editorLocalRuleSets(conditions, config))
        assertEquals(listOf("geosite:old"), RouteCustomPolicy.editorLocalRuleSets(conditions, ""))
    }

    @Test fun appendPreservesVisualSelectorsAndCustomAction() {
        val rule = Rule_DefaultOptions().apply {
            makeSingBoxRule(listOf("geosite:old"), false)
            outbound = "proxy"
            _hack_custom_config = RouteCustomPolicy.clean(
                """{"rule_set+":["geosite:new"],"action":"route","outbound":"direct"}""")
        }.asMap()
        assertEquals(listOf("geosite:old", "geosite:new"), RouteCustomPolicy.localRuleSets(rule))
        assertEquals("direct", rule["outbound"])
        assertEquals("route", rule["action"])
    }

    @Test fun metadataAndInvalidReferencesAreChecked() {
        for (config in listOf("""{"_nf_dns_target":null}""", """{"_nf_dns_target":false}""",
            """{"_nf_dns_target":"unknown"}""")) {
            assertTrue(config, runCatching { RouteCustomPolicy.clean(config) }.isFailure)
        }
        assertEquals("", RouteCustomPolicy.clean("""{"_nf_dns_target":"","_nf_match_mode":""}"""))
        assertTrue(RouteDnsChoice.eligible("""{"_nf_dns_target":"","_nf_match_mode":""}""",
            "example.org", emptyList(), "", "", "", "", "", ""))
        assertFalse(RouteDnsChoice.eligible("""{"outbound":"direct"}""",
            "example.org", emptyList(), "", "", "", "", "", ""))
        for (map in listOf(mapOf("rule_set" to listOf("geosite:../bad")),
            mapOf("rule_set" to 123), mapOf("rule_set" to ""),
            mapOf("rules" to listOf(mapOf("_nf_dns_target" to "dns-local"))))) {
            assertTrue(runCatching { RouteCustomPolicy.localRuleSets(map) }.isFailure)
        }
    }
}
