package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test

class RestoreTransactionTest {
    @Test fun successDoesNotInvokeRollback() {
        val events = mutableListOf<String>()
        RestoreTransaction.run(listOf(RestoreStep({ events.add("db") }, { events.add("undo db") }),
            RestoreStep({ events.add("settings") }, { events.add("undo settings") })))
        assertEquals(listOf("db", "settings"), events)
    }

    @Test fun everyFailedStageRollsBackInReverseOrder() {
        for (failed in 0..2) {
            val state = mutableListOf(0, 0, 0)
            val undone = mutableListOf<Int>()
            val steps = state.indices.map { index -> RestoreStep({
                state[index] = 1
                if (index == failed) error("write failed")
            }, {
                state[index] = 0
                undone.add(index)
            }) }
            assertTrue(runCatching { RestoreTransaction.run(steps) }.isFailure)
            assertEquals(listOf(0, 0, 0), state)
            assertEquals((0..failed).reversed().toList(), undone)
        }
    }

    @Test fun rollbackFailureStillAttemptsEarlierStepsAndReportsIncompleteRecovery() {
        var restored = false
        val result = runCatching { RestoreTransaction.run(listOf(
            RestoreStep({}, { restored = true }),
            RestoreStep({ error("write failed") }, { error("rollback failed") })
        )) }.exceptionOrNull()
        assertTrue(restored)
        assertTrue(result!!.message!!.contains("rollback was incomplete"))
        assertEquals(1, result.cause!!.suppressed.size)
    }
}
