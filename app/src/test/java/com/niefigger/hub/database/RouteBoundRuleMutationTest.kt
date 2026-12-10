package com.niefigger.hub.database

import com.niefigger.hub.data.route.RoutingRulePersistence
import org.junit.Assert.*
import org.junit.Test

class RouteBoundRuleMutationTest {
    private val rule = RuleEntity(id = 7L, userOrder = 3L, name = "fixture", enabled = true)

    @Test fun deleteReturnsActualCountAfterExactRowCheck() {
        val calls = mutableListOf<String>()
        for (count in listOf(0, 1)) {
            calls.clear()
            assertEquals(count, RoutingRulePersistence.deleteBoundRow(rule,
                { calls.add("read:$it"); rule.copy() },
                { calls.add("delete:$it"); count }))
            assertEquals(listOf("read:7", "delete:7"), calls)
        }
    }

    @Test fun staleOrMissingRowCannotBeDeletedOrToggled() {
        for (actual in listOf(null, rule.copy(name = "changed"), rule.copy(enabled = false))) {
            val deleted = runCatching {
                RoutingRulePersistence.deleteBoundRow(rule, { actual }, { error("unexpected delete") })
            }
            assertEquals("Routing rule changed. Reopen rules.", deleted.exceptionOrNull()?.message)
            val toggled = runCatching {
                RoutingRulePersistence.setEnabledRow(rule, false, { actual }, { _, _ -> error("unexpected update") })
            }
            assertEquals("Routing rule changed. Reopen rules.", toggled.exceptionOrNull()?.message)
        }
    }

    @Test fun toggleUpdatesOnlyBoundIdAndChecksAffectedCount() {
        val calls = mutableListOf<String>()
        RoutingRulePersistence.setEnabledRow(rule, false,
            { calls.add("read:$it"); rule.copy() },
            { id, checked -> calls.add("toggle:$id:$checked"); 1 })
        assertEquals(listOf("read:7", "toggle:7:false"), calls)
        for (count in listOf(0, 2)) {
            val failure = runCatching {
                RoutingRulePersistence.setEnabledRow(rule, true, { rule }, { _, _ -> count })
            }
            assertEquals("Routing rule no longer exists", failure.exceptionOrNull()?.message)
        }
    }

    @Test fun undoValidatesThenInsertsEachOriginalRowInInputOrder() {
        val other = rule.copy(id = 2L, userOrder = 11L)
        val calls = mutableListOf<String>()
        val rows = mutableListOf<RuleEntity>()
        RoutingRulePersistence.restoreDeletedRows(listOf(9 to rule, 1 to other),
            { calls.add("validate:${it.id}") },
            { calls.add("insert:${it.id}"); rows.add(it) })
        assertEquals(listOf("validate:7", "insert:7", "validate:2", "insert:2"), calls)
        assertSame(rule, rows[0])
        assertSame(other, rows[1])
        assertEquals(listOf(3L, 11L), rows.map { it.userOrder })
    }

    @Test fun undoStopsAtValidationOrInsertFailure() {
        val other = rule.copy(id = 2L)
        val failure = IllegalStateException("fixture")
        for (failValidation in listOf(true, false)) {
            val calls = mutableListOf<String>()
            val result = runCatching {
                RoutingRulePersistence.restoreDeletedRows(listOf(1 to rule, 2 to other),
                    { calls.add("validate:${it.id}"); if (failValidation) throw failure },
                    { calls.add("insert:${it.id}"); throw failure })
            }
            assertSame(failure, result.exceptionOrNull())
            assertEquals(if (failValidation) listOf("validate:7") else listOf("validate:7", "insert:7"), calls)
        }
    }

    @Test fun emptyUndoDoesNotTouchRows() {
        RoutingRulePersistence.restoreDeletedRows(emptyList(),
            { error("unexpected validation") }, { error("unexpected insert") })
    }
}
