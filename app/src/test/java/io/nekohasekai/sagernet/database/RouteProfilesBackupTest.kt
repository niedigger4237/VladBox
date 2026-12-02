package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.fmt.ManagedDnsRules
import org.junit.Assert.*
import org.junit.Test

class RouteProfilesBackupTest {
    private val evaluate = ManagedDnsRules.Rule(id = "candidate", name = "Evaluate", queries = "A", operation = "evaluate")
    private val respond = ManagedDnsRules.Rule(name = "Respond", operation = "respond", responseFrom = evaluate.id)
    private val dns = ManagedDnsRules.encode(listOf(evaluate, respond))
    private val defaults = RouteProfiles.Snapshot("default", "Default", emptyList(), "proxy", "remote", "[]")
    private val other = RouteProfiles.Snapshot("other", "Other", listOf(RuleEntity(name = "Direct", domains = "example.org")),
        "direct", "direct_only", dns)

    @Test fun preservesInactiveProfilesSelectedIdAndDnsReferences() {
        val backup = RouteProfiles.Backup("other", listOf(defaults, other))
        val restored = RouteProfiles.decodeBackup(RouteProfiles.encodeBackup(backup))
        assertEquals(backup, restored)
        assertEquals(evaluate.id, ManagedDnsRules.decode(restored.profiles.last().dnsRulesJson!!).last().responseFrom)
    }

    @Test fun rejectsInvalidSelectionDuplicatesAndBrokenDnsReferences() {
        for (backup in listOf(
            RouteProfiles.Backup("missing", listOf(defaults, other)),
            RouteProfiles.Backup("default", listOf(defaults, defaults)),
            RouteProfiles.Backup("other", listOf(other)),
            RouteProfiles.Backup("other", listOf(defaults, other.copy(dnsRulesJson = """[{"id":"broken","name":"Respond","operation":"respond","responseFrom":"missing","domains":"","match":"suffix","queries":"","target":"dns-direct","enabled":true}]""")))
        )) {
            assertTrue(runCatching { RouteProfiles.decodeBackup(RouteProfiles.encodeBackup(backup)) }.isFailure)
        }
    }

    @Test fun acceptsOlderSnapshotWithoutDnsRules() {
        val backup = RouteProfiles.Backup("default", listOf(defaults.copy(dnsRulesJson = null)))
        assertNull(RouteProfiles.decodeBackup(RouteProfiles.encodeBackup(backup)).profiles.single().dnsRulesJson)
    }

    @Test fun duplicatePreservesSettingsAndRulePriorityWithoutReusingIds() {
        val source = other.copy(rules = listOf(
            RuleEntity(id = 20, userOrder = 1, name = "Second", outbound = 55, enabled = true),
            RuleEntity(id = 10, userOrder = 1, name = "First", packages = setOf("org.example")),
            RuleEntity(id = 30, userOrder = 5, name = "Last", outbound = -2)
        ))
        val copy = RouteProfiles.copiedProfile(source, "new-id", " Copy ")
        assertEquals("new-id", copy.id)
        assertEquals("Copy", copy.name)
        assertEquals(listOf("First", "Second", "Last"), copy.rules.map { it.name })
        assertTrue(copy.rules.all { it.id == 0L })
        assertEquals(55L, copy.rules[1].outbound)
        assertTrue(copy.rules[1].enabled)
        assertEquals(source.routeFinal, copy.routeFinal)
        assertEquals(source.dnsMain, copy.dnsMain)
        assertEquals(source.dnsRulesJson, copy.dnsRulesJson)
        copy.rules[0].name = "Edited"
        assertEquals("First", source.rules[1].name)
        assertEquals(10L, source.rules[1].id)
    }

    @Test fun defaultAndSelectedProfilesCannotBeDeleted() {
        val third = other.copy(id = "third")
        val backup = RouteProfiles.Backup("other", listOf(defaults, other, third))
        for (id in listOf("default", "other", "missing")) {
            assertTrue(id, runCatching { RouteProfiles.withoutProfile(backup, id) }.isFailure)
        }
        val updated = RouteProfiles.withoutProfile(backup, "third")
        assertEquals("other", updated.selected)
        assertEquals(listOf(defaults, other), updated.profiles)
        assertEquals(3, backup.profiles.size)
    }

}
