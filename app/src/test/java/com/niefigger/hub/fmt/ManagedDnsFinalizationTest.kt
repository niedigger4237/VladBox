package com.niefigger.hub.fmt

import com.niefigger.hub.config.dns.DnsRuleStrategy
import com.niefigger.hub.SingBoxOptions.DNSOptions
import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.SingBoxOptions.RouteOptions
import org.junit.Assert.*
import org.junit.Test

class ManagedDnsFinalizationTest {
    private fun dns() = DNSOptions().apply {
        servers = mutableListOf()
        rules = mutableListOf()
        final_ = "dns-remote"
    }

    @Test fun forcedDirectPrecedesExplicitAndRouteDerivedEntriesWithFakeFallbackLast() {
        val dns = dns()
        val route = RouteOptions().apply { rule_set = mutableListOf() }
        val evaluate = ManagedDnsRules.Rule(id = "eval", name = "Evaluate", operation = "evaluate", domains = "example.org")
        val respond = ManagedDnsRules.Rule(id = "reply", name = "Respond", operation = "respond", responseFrom = "eval")
        ManagedDnsRules.appendTo(dns, route, ManagedDnsRules.encode(listOf(evaluate, respond)),
            true, false, { _, _ -> error("Unexpected SRS") }) { _, _ -> error("Unexpected pause") }
        val explicitRoute = DNSRule_DefaultOptions().apply {
            domain = listOf("explicit.example")
            action = "route"
            server = "dns-local"
        }
        val routeFake = DNSRule_DefaultOptions().apply {
            domain_suffix = listOf("proxy.example")
            server = "dns-fake"
            inbound = listOf("tun-in")
            query_type = DnsRuleStrategy.fakeQueryTypes
        }
        val routeTarget = DNSRule_DefaultOptions().apply {
            domain_suffix = listOf("proxy.example")
            server = "dns-remote"
        }
        dns.rules.addAll(listOf(explicitRoute, routeFake, routeTarget))
        assertEquals(listOf("evaluate", "respond"), dns.rules.take(2).map { (it as DNSRule_DefaultOptions).action })
        val original = dns.rules.toList()
        dns.servers.add(buildDnsServer("local", "dns-direct", null))
        finishManagedDnsRules(dns, true, listOf("full:bootstrap.example", "full:bootstrap.example"))

        val generated = dns.rules.filterIsInstance<DNSRule_DefaultOptions>()
        assertEquals(original.size + 2, generated.size)
        assertEquals("dns-direct", generated.first().server)
        assertEquals(listOf("bootstrap.example"), generated.first().domain)
        assertEquals(original, generated.subList(1, generated.lastIndex))
        assertNull(routeFake.disable_cache)
        val fallback = generated.last()
        assertEquals("dns-fake", fallback.server)
        assertEquals(listOf("tun-in"), fallback.inbound)
        assertEquals(listOf("A", "AAAA"), fallback.query_type)
        assertEquals(true, fallback.disable_cache)
        assertEquals(listOf("dns-direct", "dns-fake"), dns.servers.map { it.tag })
        val fakeServer = dns.servers.last().asMap()
        assertEquals("fakeip", fakeServer["type"])
        assertEquals("198.18.0.0/15", fakeServer["inet4_range"])
        assertFalse(fakeServer.containsKey("inet6_range"))
        assertEquals("dns-remote", dns.final_)
    }

    @Test fun disabledOrIncompatibleFakeIpDoesNotChangeExistingRulesOrFinal() {
        for ((requested, strategy) in listOf(false to "prefer_ipv4", true to "ipv6_only")) {
            val dns = dns()
            val existing = DNSRule_DefaultOptions().apply {
                domain = listOf("direct.example")
                server = "dns-direct"
            }
            dns.rules.add(existing)
            val useFakeDns = DnsRuleStrategy.fakeDnsEnabled(requested, strategy)
            finishManagedDnsRules(dns, useFakeDns, listOf("full:bootstrap.example"))
            assertEquals(2, dns.rules.size)
            assertSame(existing, dns.rules.last())
            assertEquals("dns-direct", (dns.rules.first() as DNSRule_DefaultOptions).server)
            assertTrue(dns.servers.isEmpty())
            assertEquals("dns-remote", dns.final_)
        }
    }

    @Test fun absentBootstrapDomainsDoNotAddEmptyRuleAndRootNeverGetsFakeIp() {
        val enabled = dns()
        finishManagedDnsRules(enabled, true, emptyList())
        assertEquals("dns-fake", (enabled.rules.single() as DNSRule_DefaultOptions).server)
        for ((forTest, vpn) in listOf(false to false, true to true)) {
            val disabled = dns()
            val requested = DnsRuleStrategy.fakeDnsRequested(true, forTest, vpn)
            assertFalse(requested)
            finishManagedDnsRules(disabled, DnsRuleStrategy.fakeDnsEnabled(requested, "prefer_ipv4"), emptyList())
            assertTrue(disabled.rules.isEmpty())
            assertTrue(disabled.servers.isEmpty())
        }
    }
}
