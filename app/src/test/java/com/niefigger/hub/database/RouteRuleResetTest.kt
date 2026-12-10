package com.niefigger.hub.database

import org.junit.Assert.*
import org.junit.Test

class RouteRuleResetTest {
    @Test fun currentProfileResetsRulesThenClearsCreationFlag() {
        val calls = mutableListOf<String>()
        RouteRuleReset.resetWithinFence("default",
            { calls.add("selected"); "default" },
            { calls.add("reset") },
            { calls.add("flag") })
        assertEquals(listOf("selected", "reset", "flag"), calls)
    }

    @Test fun changedProfileAfterConfirmationNeverWritesEitherStore() {
        val calls = mutableListOf<String>()
        val result = runCatching {
            RouteRuleReset.resetWithinFence("old",
                { calls.add("selected"); "new" },
                { calls.add("reset") },
                { calls.add("flag") })
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals("Routing profile changed. Reopen rules.", result.exceptionOrNull()?.message)
        assertEquals(listOf("selected"), calls)
    }

    @Test fun failedSelectionReadDoesNotResetRulesOrFlag() {
        val failure = IllegalStateException("selection unavailable")
        assertSame(failure, runCatching {
            RouteRuleReset.resetWithinFence("default", { throw failure },
                { error("unexpected reset") }, { error("unexpected flag") })
        }.exceptionOrNull())
    }

    @Test fun failedResetDoesNotClearCreationFlag() {
        val failure = IllegalStateException("write failed")
        assertSame(failure, runCatching {
            RouteRuleReset.resetWithinFence("default", { "default" },
                { throw failure }, { error("unexpected flag") })
        }.exceptionOrNull())
    }

    @Test fun flagWriteFailurePropagatesWithoutRepeatingReset() {
        val failure = IllegalStateException("flag failed")
        var resets = 0
        assertSame(failure, runCatching {
            RouteRuleReset.resetWithinFence("default", { "default" },
                { resets++ }, { throw failure })
        }.exceptionOrNull())
        assertEquals(1, resets)
    }
}
