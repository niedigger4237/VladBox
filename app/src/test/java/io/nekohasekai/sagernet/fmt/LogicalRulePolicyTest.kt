package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class LogicalRulePolicyTest {
    @Test fun routeActionsRemainOutsideMatchChildren() {
        val flat = mapOf("domain_suffix" to listOf("example.org"), "port" to listOf(443),
            "port_range" to listOf("1000:2000"), "action" to "route", "outbound" to "proxy")
        val result = LogicalRulePolicy.route("or", flat)
        assertEquals("logical", result["type"])
        assertEquals("or", result["mode"])
        assertEquals("proxy", result["outbound"])
        val children = result["rules"] as List<*>
        assertEquals(2, children.size)
        assertEquals(mapOf("port" to listOf(443), "port_range" to listOf("1000:2000")), children[1])
        assertEquals(true, LogicalRulePolicy.route("not", flat)["invert"])
        assertEquals("and", LogicalRulePolicy.route("not", flat)["mode"])
    }
    @Test fun markerIsNotSentToCoreAndDnsDerivationIsDisabled() {
        val value = LogicalRulePolicy.update("""{"ip_version":4}""", "and")
        assertEquals("and", LogicalRulePolicy.mode(value))
        assertEquals("""{"ip_version":4}""", LogicalRulePolicy.clean(value))
        assertFalse(RouteAdvancedConditions.deriveDns(value, "tcp"))
        assertTrue(runCatching { LogicalRulePolicy.update("""{"action":"sniff"}""", "or") }.isFailure)
        assertTrue(runCatching { LogicalRulePolicy.route("and", mapOf("outbound" to "proxy")) }.isFailure)
    }
    @Test fun dnsEvaluateKeepsActionAndTagAtTopLevel() {
        val flat = mapOf("domain" to listOf("example.org"), "query_type" to listOf("A"),
            "action" to "evaluate", "server" to "dns-direct", "tag" to "eval", "rewrite_ttl" to 0L)
        val result = LogicalRulePolicy.dns("and", flat)
        assertEquals("evaluate", result["action"])
        assertEquals("eval", result["tag"])
        assertEquals(0L, result["rewrite_ttl"])
        assertEquals(2, (result["rules"] as List<*>).size)
        val rule = ManagedDnsRules.Rule(name = "Response", operation = "respond",
            responseFrom = "eval", logicalMode = "or")
        assertTrue(runCatching { ManagedDnsRules.validate(rule) }.isFailure)
    }

    @Test fun invalidPersistedMarkersAreNotCoercedToDefault() {
        for (config in listOf(
            """{"_nf_match_mode":null}""", """{"_nf_match_mode":false}""",
            """{"_nf_match_mode":["and"]}""", """{"_nf_match_mode":"xor"}""",
            """{"_nf_match_mode":"and","ip_version":"4"}""",
            """{"_nf_match_mode":"and","ip_version":5}""",
            """{"_nf_match_mode":"or","ip_is_private":"false"}""",
            """{"_nf_match_mode":"not","package_name_regex":[false]}""",
            """{"_nf_match_mode":"and","action":"reject"}"""
        )) {
            assertTrue(config, runCatching { LogicalRulePolicy.validatedMode(config) }.isFailure)
            assertTrue(config, runCatching { LogicalRulePolicy.clean(config) }.isFailure)
        }
        assertEquals("", LogicalRulePolicy.clean("""{"_nf_match_mode":""}"""))
        assertEquals("""{"action":"sniff"}""", LogicalRulePolicy.clean("""{"action":"sniff"}"""))
    }

    @Test fun actualSerializedLogicalRulePreservesGroupedConditionsAndOuterAction() {
        val options = moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions().apply {
            domain_suffix = listOf("example.org", ".ru")
            domain = listOf("exact.example.org")
            ip_cidr = listOf("192.0.2.0/24")
            ip_is_private = true
            rule_set = listOf("geoip:ru", "geosite:category-ru")
            port = listOf(443)
            port_range = listOf("8000:9000")
            _hack_custom_config = """{"ip_version":4,"source_ip_is_private":true}"""
            action = "reject"
        }
        for (mode in listOf("and", "or", "not")) {
            val compiled = moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions().apply {
                _hack_config_map.putAll(LogicalRulePolicy.route(mode, options.asMap()))
            }.asMap()
            assertEquals("logical", compiled["type"])
            assertEquals(if (mode == "or") "or" else "and", compiled["mode"])
            assertEquals(if (mode == "not") true else null, compiled["invert"])
            assertEquals("reject", compiled["action"])
            assertFalse(compiled.containsKey("outbound"))
            val children = (compiled["rules"] as List<*>).map { it as Map<*, *> }
            assertEquals(6, children.size)
            assertTrue(children.all { !it.containsKey("action") && !it.containsKey("outbound") })
            assertEquals(setOf("domain", "domain_suffix"), children[0].keys)
            assertEquals(setOf("ip_cidr", "ip_is_private"), children[1].keys)
            assertEquals(listOf("geoip:ru", "geosite:category-ru"), children[2]["rule_set"])
            assertEquals(setOf("port", "port_range"), children[3].keys)
            assertEquals(true, children[4]["source_ip_is_private"])
            assertEquals(4, (children[5]["ip_version"] as Number).toInt())
        }
    }

}
