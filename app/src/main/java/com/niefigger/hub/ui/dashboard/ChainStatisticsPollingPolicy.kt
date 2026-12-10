package com.niefigger.hub.ui.dashboard

/** Dialog-owned retry cadence. No scheduler, background service or I/O. */
internal class ChainStatisticsPollingPolicy {
    enum class Outcome { LIVE, UNAVAILABLE, FAILURE, CHANGED }

    private var failures = 0

    fun reset() { failures = 0 }

    fun nextDelay(outcome: Outcome): Long = when (outcome) {
        Outcome.LIVE -> { reset(); 1_000L }
        Outcome.UNAVAILABLE -> { reset(); 5_000L }
        Outcome.CHANGED -> { reset(); 250L }
        Outcome.FAILURE -> {
            failures = (failures + 1).coerceAtMost(4)
            when (failures) {
                1 -> 2_000L
                2 -> 4_000L
                3 -> 8_000L
                else -> 15_000L
            }
        }
    }
}
