package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test

class RuleOrderPolicyTest {
    private fun row(id: Long, order: Long) = RuleOrderPolicy.Entry(id, order)

    @Test fun movingAcrossDuplicateLegacyPrioritiesCreatesUniqueOrder() {
        val before = listOf(row(10, 1), row(20, 1), row(30, 8))
        val changes = RuleOrderPolicy.plan(before, before, listOf(30, 20, 10))
        val after = before.associateBy { it.id }.toMutableMap()
        changes.forEach { after[it.id] = it }
        assertEquals(listOf(row(30, 1), row(20, 2), row(10, 3)), after.values.sortedBy { it.order })
    }

    @Test fun staleAndMalformedMovesFailInsteadOfOverwriting() {
        val before = listOf(row(10, 1), row(20, 2))
        for (current in listOf(before.reversed(), before.dropLast(1), before + row(30, 3),
            listOf(row(10, 2), row(20, 3)))) {
            assertTrue(runCatching { RuleOrderPolicy.plan(before, current, listOf(20, 10)) }.isFailure)
        }
        for (desired in listOf(listOf(10L), listOf(20L, 20L), listOf(20L, 30L))) {
            assertTrue(runCatching { RuleOrderPolicy.plan(before, before, desired) }.isFailure)
        }
        assertTrue(RuleOrderPolicy.plan(before, before, listOf(10, 20)).isEmpty())
    }
}
