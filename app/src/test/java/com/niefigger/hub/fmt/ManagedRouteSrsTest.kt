package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.DNSOptions
import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.SingBoxOptions.Inbound_MixedOptions
import com.niefigger.hub.SingBoxOptions.Inbound_TunOptions
import com.niefigger.hub.SingBoxOptions.RouteOptions
import com.niefigger.hub.SingBoxOptions.RuleSet
import org.junit.Assert.*
import org.junit.Test

class ManagedRouteSrsTest {
    private fun asset(name: String) = RuleSet().apply { tag = name }
    private fun tun(vararg tags: String) = Inbound_TunOptions().apply {
        route_exclude_address_set = tags.toList()
    }

    @Test fun rootTunRegistersBypassTagsEvenWithoutTrafficRules() {
        val route = RouteOptions().apply {
            rules = mutableListOf()
            rule_set = mutableListOf()
        }
        var calls = 0
        finalizeManagedRouteSrs(route, listOf(tun("geoip:ru", "geoip:private"),
            Inbound_MixedOptions(), tun("geoip:ru", "geoip:cn"), Inbound_TunOptions()), true) { tags, additions ->
            calls++
            assertEquals(listOf("geoip:ru", "geoip:private", "geoip:cn"), tags)
            assertSame(route.rule_set, additions)
            tags.forEach { additions.add(asset(it)) }
        }
        assertEquals(1, calls)
        assertTrue(route.rules.isEmpty())
        assertEquals(listOf("geoip:ru", "geoip:private", "geoip:cn"), route.rule_set.map { it.tag })
    }

    @Test fun rootTunStillRegistersExistingTagsAndKeepsFirstAsset() {
        val first = asset("geoip:ru")
        val second = asset("geosite:ru")
        val route = RouteOptions().apply {
            rule_set = mutableListOf(first, second, asset("geoip:ru"))
        }
        finalizeManagedRouteSrs(route, listOf(tun("geoip:ru", "geoip:cn")), true) { tags, additions ->
            assertEquals(listOf("geoip:ru", "geoip:cn"), tags)
            assertEquals(3, additions.size)
            tags.forEach { additions.add(asset(it)) }
        }
        assertEquals(listOf("geoip:ru", "geosite:ru", "geoip:cn"), route.rule_set.map { it.tag })
        assertSame(first, route.rule_set[0])
        assertSame(second, route.rule_set[1])
    }

    @Test fun nonRootAndEmptyBypassStillDeduplicateWithoutRegistration() {
        for (rootTun in listOf(false, true)) {
            val first = asset("geoip:ru")
            val route = RouteOptions().apply {
                rule_set = mutableListOf(first, asset("geoip:ru"))
            }
            val inbounds = if (rootTun) listOf(Inbound_TunOptions(), tun()) else listOf(tun("geoip:cn"))
            finalizeManagedRouteSrs(route, inbounds, rootTun) { _, _ ->
                error("No bypass registration expected")
            }
            assertEquals(1, route.rule_set.size)
            assertSame(first, route.rule_set.single())
        }
        val absent = RouteOptions()
        finalizeManagedRouteSrs(absent, emptyList(), true) { _, _ -> error("No tags") }
        assertNull(absent.rule_set)
    }

    @Test fun registrationFailurePropagatesBeforeDeduplication() {
        val route = RouteOptions().apply {
            rule_set = mutableListOf(asset("geoip:ru"), asset("geoip:ru"))
        }
        val failure = IllegalStateException("missing asset")
        val caught = runCatching {
            finalizeManagedRouteSrs(route, listOf(tun("geoip:cn", "geoip:de")), true) { tags, additions ->
                additions.add(asset(tags.first()))
                throw failure
            }
        }.exceptionOrNull()
        assertSame(failure, caught)
        assertEquals(listOf("geoip:ru", "geoip:ru", "geoip:cn"), route.rule_set.map { it.tag })
    }

    @Test fun managedDnsRegistersOnlyMissingAssetsAfterKernelBypassFinalization() {
        val existing = asset("geosite:ru")
        val route = RouteOptions().apply {
            rule_set = mutableListOf(existing)
        }
        val dns = DNSOptions().apply { rules = mutableListOf() }
        val calls = mutableListOf<List<String>>()
        val register: (List<String>, MutableList<RuleSet>) -> Unit = { tags, additions ->
            calls.add(tags)
            assertTrue(dns.rules.isEmpty())
            tags.forEach { additions.add(asset(it)) }
        }
        finalizeManagedRouteSrs(route, listOf(tun("geoip:ru")), true, register)
        val bypass = route.rule_set.last()
        val evaluate = ManagedDnsRules.Rule(id = "entry", name = "Evaluate", operation = "evaluate",
            srs = listOf("geosite:ru", "geosite:private"))
        val respond = ManagedDnsRules.Rule(id = "reply", name = "Respond", operation = "respond",
            responseFrom = evaluate.id, responseSrs = listOf("geoip:ru", "geoip:cn"))
        ManagedDnsRules.appendTo(dns, route, ManagedDnsRules.encode(listOf(evaluate, respond)),
            true, true, register) { _, _ -> error("Unexpected pause") }
        assertEquals(listOf(listOf("geoip:ru"), listOf("geosite:private", "geoip:cn")), calls)
        assertEquals(listOf("geosite:ru", "geoip:ru", "geosite:private", "geoip:cn"),
            route.rule_set.map { it.tag })
        assertSame(existing, route.rule_set[0])
        assertSame(bypass, route.rule_set[1])
        assertEquals(listOf("evaluate", "respond"),
            dns.rules.filterIsInstance<DNSRule_DefaultOptions>().map { it.action })
    }
}
