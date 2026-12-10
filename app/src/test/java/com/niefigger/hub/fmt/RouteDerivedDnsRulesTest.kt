package com.niefigger.hub.fmt

import com.niefigger.hub.config.routing.RouteConditionValidation
import com.niefigger.hub.config.dns.DnsRoutingPolicy
import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.database.RuleEntity
import org.junit.Assert.*
import org.junit.Test

class RouteDerivedDnsRulesTest {
    private val remote = DnsRoutingPolicy.resolve("remote", false, false)
    private val directOnly = DnsRoutingPolicy.resolve("direct_only", false, false)

    private fun stage(
        rule: RuleEntity, plan: DnsRoutingPolicy.Plan = remote,
        automatic: Boolean = true, fake: Boolean = false, bootstrap: Boolean = false,
        vpn: Boolean = true, uids: List<Int> = emptyList(), tag: String = "proxy",
        paused: MutableList<RouteDnsChoice.Pause> = mutableListOf(),
    ): List<DNSRule_DefaultOptions> {
        val domains = rule.domains.takeIf { it.isNotBlank() }?.let(RouteConditionValidation::domains)
        val pending = mutableListOf<DNSRule_DefaultOptions>()
        appendRouteDerivedDnsRules(pending, rule, uids, domains, vpn, plan,
            bootstrap, automatic, fake, tag) { paused.add(it) }
        return pending
    }

    @Test fun explicitTargetsOverrideAutomaticAndDoNotAddFakeIp() {
        val rule = RuleEntity(domains = "geosite:ru,full:EXAMPLE.ORG",
            config = RouteDnsChoice.update("", "dns-bootstrap"))
        for (automatic in listOf(false, true)) {
            for (bootstrap in listOf(false, true)) {
                val dns = stage(rule, automatic = automatic, bootstrap = bootstrap, fake = true).single()
                assertEquals("route", dns.action)
                assertEquals(if (bootstrap) "dns-bootstrap" else "dns-local", dns.server)
                assertEquals(listOf("geosite:ru"), dns.rule_set)
                assertEquals(listOf("example.org"), dns.domain)
                assertNull(dns.inbound)
            }
        }
        val blocked = stage(rule.copy(config = RouteDnsChoice.update("", "block")),
            automatic = false, fake = true).single()
        assertEquals("predefined", blocked.action)
        assertEquals("NXDOMAIN", blocked.rcode)
    }

    @Test fun automaticTargetsKeepFakeIpBeforeNormalTargetAndBlockUsesNoerror() {
        val rule = RuleEntity(domains = "example.org")
        for (id in listOf(0L, 42L)) {
            val rules = stage(rule.copy(outbound = id), fake = true)
            assertEquals(listOf("dns-fake", "dns-remote"), rules.map { it.server })
            assertEquals(listOf("tun-in"), rules.first().inbound)
            assertEquals(listOf("A", "AAAA"), rules.first().query_type)
            assertNull(rules.first().disable_cache)
            assertEquals(listOf("example.org"), rules.last().domain_suffix)
        }
        assertEquals("dns-direct", stage(rule, plan = directOnly).single().server)
        assertEquals("dns-direct", stage(rule.copy(outbound = -1), fake = true, tag = "bypass").single().server)
        val blocked = stage(rule.copy(outbound = -2), fake = true, tag = "block").single()
        assertEquals("predefined", blocked.action)
        assertEquals("NOERROR", blocked.rcode)
        assertTrue(stage(rule, automatic = false, fake = true).isEmpty())
        assertTrue(stage(rule, tag = "").isEmpty())
    }

    @Test fun pausedExplicitTargetsNeverFallBackToAutomatic() {
        val rule = RuleEntity(id = 7, domains = "example.org",
            config = RouteDnsChoice.update("", "dns-remote"))
        val pauses = mutableListOf<RouteDnsChoice.Pause>()
        assertTrue(stage(rule, plan = directOnly, fake = true, paused = pauses).isEmpty())
        assertTrue(stage(rule.copy(sourcePort = "53"), paused = pauses).isEmpty())
        assertTrue(stage(rule.copy(packages = setOf("example.app")), vpn = false,
            uids = listOf(10001), paused = pauses).isEmpty())
        assertEquals(listOf(RouteDnsChoice.Pause.REMOTE_DISABLED,
            RouteDnsChoice.Pause.INCOMPATIBLE_CONDITIONS,
            RouteDnsChoice.Pause.APPLICATION_SCOPE_UNAVAILABLE), pauses)
        assertTrue(stage(rule.copy(config = "", port = "443")).isEmpty())
        assertTrue(stage(rule.copy(config = LogicalRulePolicy.update("", "or"))).isEmpty())
    }

    @Test fun applicationOnlyRulesKeepUidScopeAndInvalidMetadataStillFails() {
        val rule = RuleEntity(id = 8, name = "App DNS", packages = setOf("example.app"))
        val dns = stage(rule, uids = listOf(10001)).single()
        assertEquals(listOf(10001), dns.user_id)
        assertNull(dns.domain)
        assertTrue(stage(rule, vpn = false, uids = listOf(10001)).isEmpty())
        assertTrue(stage(rule).isEmpty())
        val error = runCatching {
            stage(rule.copy(config = """{"_nf_dns_target":false}"""), automatic = false)
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals("Routing rule App DNS: invalid DNS target", error?.message)
    }
}
