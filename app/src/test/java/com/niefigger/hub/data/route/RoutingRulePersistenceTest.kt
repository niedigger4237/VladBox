package com.niefigger.hub.data.route

import com.niefigger.hub.database.RuleEntity
import org.junit.Assert.*
import org.junit.Test

class RoutingRulePersistenceTest {
    @Test fun optionalProfileCheckDoesNotReadSelection() {
        RoutingRulePersistence.requireProfile(null) { error("Unexpected profile read") }
    }

    @Test fun staleProfileIsRejectedAndCurrentProfileAccepted() {
        var reads = 0
        RoutingRulePersistence.requireProfile("default") { reads++; "default" }
        val failure = runCatching {
            RoutingRulePersistence.requireProfile("default") { reads++; "other" }
        }.exceptionOrNull()
        assertEquals(2, reads)
        assertTrue(failure is IllegalStateException)
        assertEquals("Routing profile changed. Reopen rules.", failure?.message)
    }

    @Test fun optionalRuleCheckDoesNotReadRow() {
        RoutingRulePersistence.requireRule(null) { error("Unexpected rule read") }
    }

    @Test fun ruleSnapshotMustMatchIncludingMissingRow() {
        val expected = RuleEntity(id = 7, name = "Fixture", domains = "example.org")
        RoutingRulePersistence.requireRule(expected) { expected.copy() }
        for (actual in listOf(expected.copy(domains = "changed.example.org"), null)) {
            val failure = runCatching {
                RoutingRulePersistence.requireRule(expected) { actual }
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals("Routing rule changed. Reopen the editor.", failure?.message)
        }
    }

    @Test fun readFailurePropagatesUnchanged() {
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            RoutingRulePersistence.requireProfile("default") { throw failure }
        }.exceptionOrNull())
        assertSame(failure, runCatching {
            RoutingRulePersistence.requireRule(RuleEntity(id = 7)) { throw failure }
        }.exceptionOrNull())
    }
}
