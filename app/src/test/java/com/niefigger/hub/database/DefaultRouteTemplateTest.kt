package com.niefigger.hub.database

import org.junit.Assert.*
import org.junit.Test

class DefaultRouteTemplateTest {
    @Test fun defaultsPreserveExactOrderAndRoutingTargets() {
        val rules = DefaultRouteTemplate.defaultRules()
        assertEquals(listOf("Ads", "Analysis", "Direct IP", "Direct Domain"), rules.map { it.name })
        assertEquals(listOf(1L, 2L, 3L, 4L), rules.map { it.userOrder })
        assertEquals(listOf(-2L, -2L, -1L, -1L), rules.map { it.outbound })
        assertTrue(rules.all { it.enabled && it.id == 0L })
        assertEquals("geosite:category-ads-all", rules[0].domains)
        assertEquals("appcenter.ms\nfirebase.io\ncrashlytics.com", rules[1].domains)
        assertEquals("geoip:ru\ngeoip:private", rules[2].ip)
        assertEquals(listOf("geosite:category-gov-ru", "geosite:category-ru", "geosite:ru-suffixes",
            "geosite:yandex", "geosite:mailru", "geosite:vk", "geosite:private"),
            rules[3].domains.lines())
        assertEquals("", rules[2].domains)
        assertEquals("", rules[3].ip)
    }

    @Test fun eachInstallationBuildsFreshRows() {
        val first = DefaultRouteTemplate.defaultRules()
        first[0].name = "Customized"
        first[1].id = 7L
        val second = DefaultRouteTemplate.defaultRules()
        assertEquals("Ads", second[0].name)
        assertEquals(0L, second[1].id)
        assertNotSame(first[0], second[0])
    }

    @Test fun nonDefaultProfileDoesNotReadOrWriteRules() {
        DefaultRouteTemplate.migrateAnalysis({ "other" },
            { error("Unexpected read") }, { error("Unexpected write") })
    }

    @Test fun onlyExactLegacyAnalysisDomainsAreMigrated() {
        val old = "domain:appcenter.ms\ndomain:firebase.io\ndomain:crashlytics.com"
        val modern = "appcenter.ms\nfirebase.io\ncrashlytics.com"
        val first = RuleEntity(id = 7, name = "Analysis", domains = old, enabled = false,
            userOrder = 12, outbound = 42, config = "custom", port = "443")
        val second = first.copy(id = 8, enabled = true)
        val custom = first.copy(id = 9, domains = "$old\nexample.org")
        val renamed = first.copy(id = 10, name = "Other")
        val current = first.copy(id = 11, domains = modern)
        val rows = listOf(first, custom, renamed, second, current)
        val expected = listOf(first.copy(domains = modern), second.copy(domains = modern))
        val calls = mutableListOf<String>()
        val written = mutableListOf<RuleEntity>()
        DefaultRouteTemplate.migrateAnalysis(
            { calls.add("selected"); "default" },
            { calls.add("read"); rows },
            { calls.add("write"); written.add(it) })
        assertEquals(listOf("selected", "read", "write", "write"), calls)
        assertEquals(expected, written)
        assertSame(first, written[0])
        assertSame(second, written[1])
        assertEquals("$old\nexample.org", custom.domains)
        assertEquals(old, renamed.domains)
        assertEquals(modern, current.domains)
        DefaultRouteTemplate.migrateAnalysis({ "default" }, { rows },
            { error("Already migrated rows must not be written") })
    }

    @Test fun migrationWriteFailurePropagatesBeforeRemainingRows() {
        val old = "domain:appcenter.ms\ndomain:firebase.io\ndomain:crashlytics.com"
        val first = RuleEntity(id = 7, name = "Analysis", domains = old)
        val second = first.copy(id = 8)
        val failure = IllegalStateException("write failed")
        val actual = runCatching {
            DefaultRouteTemplate.migrateAnalysis({ "default" }, { listOf(first, second) },
                { assertSame(first, it); throw failure })
        }.exceptionOrNull()
        assertSame(failure, actual)
        assertEquals(old, second.domains)
    }
}
