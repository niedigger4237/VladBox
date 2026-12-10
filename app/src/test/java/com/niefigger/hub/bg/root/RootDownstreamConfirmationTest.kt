package com.niefigger.hub.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootDownstreamConfirmationTest {
    private val confirmation = RootDownstreamConfirmation<String>(1200L)
    private var clock = 100L
    private fun observe(value: String) =
        confirmation.remaining(value, { old, next -> old != next }) { clock }

    @Test fun firstObservationWaitsAndSameCandidateConfirmsAtDeadline() {
        confirmation.enterEpoch(0L)
        assertEquals(1200L, observe("ap0"))
        clock = 1299L
        assertEquals(1L, observe("ap0"))
        clock = 1300L
        assertNull(observe("ap0"))
        assertEquals(1200L, observe("ap0"))
    }

    @Test fun changedCandidateStartsNewConfirmationWindow() {
        assertEquals(1200L, observe("ap0"))
        clock = 1000L
        assertEquals(1200L, observe("rndis0"))
        clock = 1300L
        assertEquals(900L, observe("rndis0"))
        clock = 2200L
        assertNull(observe("rndis0"))
    }

    @Test fun newEpochDiscardsCandidateButSameEpochPreservesIt() {
        confirmation.enterEpoch(1L)
        assertEquals(1200L, observe("ap0"))
        clock = 800L
        confirmation.enterEpoch(1L)
        assertEquals(500L, observe("ap0"))
        confirmation.enterEpoch(2L)
        assertEquals(1200L, observe("ap0"))
    }

    @Test fun invalidObservationResetRequiresFreshConfirmation() {
        assertEquals(1200L, observe("ap0"))
        clock = 2000L
        confirmation.reset()
        assertEquals(1200L, observe("ap0"))
    }

    @Test fun comparisonUsesOriginalCandidateAndNativeEquivalence() {
        val seen = mutableListOf<Pair<String, String>>()
        fun sample(value: String) = confirmation.remaining(value, { old, next ->
            seen += old to next
            old.substringBefore(':') != next.substringBefore(':')
        }) { clock }
        assertEquals(1200L, sample("ap0:1"))
        clock = 800L
        assertEquals(500L, sample("ap0:2"))
        clock = 1300L
        assertNull(sample("ap0:3"))
        assertEquals(listOf("ap0:1" to "ap0:2", "ap0:1" to "ap0:3"), seen)
    }

    @Test fun clockReadFollowsComparisonAndRunsOncePerObservation() {
        val calls = mutableListOf<String>()
        fun sample(value: String) = confirmation.remaining(value, { old, next ->
            calls += "compare"
            old != next
        }) {
            calls += "clock"
            clock
        }
        assertEquals(1200L, sample("ap0"))
        assertEquals(1200L, sample("rndis0"))
        assertEquals(1200L, sample("rndis0"))
        assertEquals(listOf("clock", "compare", "clock", "compare", "clock"), calls)
    }
}
