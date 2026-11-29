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
}
