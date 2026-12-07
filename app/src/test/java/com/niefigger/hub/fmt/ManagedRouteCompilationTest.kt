package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.SingBoxOptions.RouteOptions
import com.niefigger.hub.SingBoxOptions.RuleSet
import com.niefigger.hub.SingBoxOptions.Rule_DefaultOptions
import com.niefigger.hub.database.RuleEntity
import org.junit.Assert.*
import org.junit.Test

class ManagedRouteCompilationTest {
    private fun route() = RouteOptions().apply {
        rules = mutableListOf()
        rule_set = mutableListOf()
    }

    private fun asset(name: String) = RuleSet().apply { tag = name }
    private fun dns() = DNSRule_DefaultOptions().apply {
        domain = listOf("example.org")
        server = "dns-direct"
    }

    @Test fun customEffectiveReferencesAreRegisteredBeforePublishingRouteAndDns() {
        val route = route()
        val existing = Rule_DefaultOptions().apply { outbound = "proxy" }
        route.rules.add(existing)
        route.rule_set.add(asset("geosite:existing"))
        val publishedDns = mutableListOf<DNSRule_DefaultOptions>()
        val pending = dns()
        val rule = RuleEntity(name = "Custom",
            config = """{"rule_set":["geosite:new"],"rules":[{"rule_set":"geoip:ru"},{"rule_set":["external-tag","geosite:new"]}]}""")
        val options = Rule_DefaultOptions().apply {
            rule_set = listOf("geosite:old")
            outbound = "proxy"
            _hack_custom_config = RouteCustomPolicy.clean(rule.config)
        }
        appendCompiledRouteRule(route, publishedDns, rule, options, "", "proxy",
            listOf(pending, DNSRule_DefaultOptions())) { tags, additions ->
            assertEquals(listOf("geosite:new", "geoip:ru"), tags)
            assertEquals(listOf(existing), route.rules)
            assertEquals(listOf("geosite:existing"), route.rule_set.map { it.tag })
            assertTrue(publishedDns.isEmpty())
            tags.forEach { additions.add(asset(it)) }
        }
        assertSame(existing, route.rules.first())
        assertSame(options, route.rules.last())
        assertEquals(listOf("geosite:existing", "geosite:new", "geoip:ru"), route.rule_set.map { it.tag })
        assertEquals(listOf(pending), publishedDns)
    }

    @Test fun logicalBlockUsesRejectAndRegistersNestedSrs() {
        val route = route()
        val rule = RuleEntity(name = "Logical", config = LogicalRulePolicy.update("", "not"))
        val options = Rule_DefaultOptions().apply {
            domain = listOf("example.org")
            rule_set = listOf("geosite:ru")
            outbound = "block"
            _hack_custom_config = RouteCustomPolicy.clean(rule.config)
        }
        appendCompiledRouteRule(route, mutableListOf(), rule, options, "not", "block",
            emptyList()) { tags, additions ->
            assertEquals(listOf("geosite:ru"), tags)
            tags.forEach { additions.add(asset(it)) }
        }
        val effective = route.rules.single().asMap()
        assertEquals("logical", effective["type"])
        assertEquals("and", effective["mode"])
        assertEquals(true, effective["invert"])
        assertEquals("reject", effective["action"])
        assertNull(effective["outbound"])
        assertEquals(listOf("geosite:ru"), route.rule_set.map { it.tag })
    }

    @Test fun emptyOrdinaryRuleDoesNotPublishStagedDnsOrRegisterAssets() {
        val route = route()
        val publishedDns = mutableListOf<DNSRule_DefaultOptions>()
        appendCompiledRouteRule(route, publishedDns, RuleEntity(), Rule_DefaultOptions(),
            "", "proxy", listOf(dns())) { _, _ -> error("Empty rule must not register assets") }
        assertTrue(route.rules.isEmpty())
        assertTrue(route.rule_set.isEmpty())
        assertTrue(publishedDns.isEmpty())
    }

    @Test fun registrationFailureKeepsAllPublishedListsUnchanged() {
        val route = route()
        val existing = Rule_DefaultOptions()
        route.rules.add(existing)
        route.rule_set.add(asset("geosite:existing"))
        val publishedDns = mutableListOf(dns())
        val originalDns = publishedDns.single()
        val options = Rule_DefaultOptions().apply { rule_set = listOf("geosite:ru", "geoip:ru") }
        val failure = runCatching {
            appendCompiledRouteRule(route, publishedDns, RuleEntity(name = "Missing asset"),
                options, "", "proxy", listOf(dns())) { tags, additions ->
                additions.add(asset(tags.first()))
                error("missing asset")
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("Routing rule Missing asset: missing asset", failure?.message)
        assertEquals("missing asset", failure?.cause?.message)
        assertEquals(listOf(existing), route.rules)
        assertEquals(listOf("geosite:existing"), route.rule_set.map { it.tag })
        assertEquals(listOf(originalDns), publishedDns)
    }
}
