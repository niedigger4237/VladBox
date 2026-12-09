package com.niefigger.hub.ui.dashboard

import com.niefigger.hub.ui.dashboard.ChainStatisticsPollingPolicy.Outcome
import org.junit.Assert.assertEquals
import org.junit.Test

class ChainStatisticsPollingPolicyTest {
    @Test fun failuresBackOffAndAreBounded() {
        val policy = ChainStatisticsPollingPolicy()
        assertEquals(listOf(2000L, 4000L, 8000L, 15000L, 15000L),
            List(5) { policy.nextDelay(Outcome.FAILURE) })
    }

    @Test fun recoveryAndSelectionChangeResetBackoff() {
        val policy = ChainStatisticsPollingPolicy()
        repeat(4) { policy.nextDelay(Outcome.FAILURE) }
        assertEquals(1000L, policy.nextDelay(Outcome.LIVE))
        assertEquals(2000L, policy.nextDelay(Outcome.FAILURE))
        assertEquals(250L, policy.nextDelay(Outcome.CHANGED))
        assertEquals(2000L, policy.nextDelay(Outcome.FAILURE))
        assertEquals(5000L, policy.nextDelay(Outcome.UNAVAILABLE))
        assertEquals(2000L, policy.nextDelay(Outcome.FAILURE))
        policy.nextDelay(Outcome.FAILURE)
        policy.reset()
        assertEquals(2000L, policy.nextDelay(Outcome.FAILURE))
    }
}
