package com.niefigger.hub.service.traffic

import org.junit.Assert.*
import org.junit.Test

class RootTrafficSamplingPolicyTest {
    @Test fun connectedScreenOnAlwaysSamples() {
        assertTrue(RootTrafficSamplingPolicy.shouldStream(true, true, true))
        assertTrue(RootTrafficSamplingPolicy.shouldStream(true, true, false))
    }

    @Test fun screenOffOnlyPausesWhenTotalsAreVerified() {
        assertFalse(RootTrafficSamplingPolicy.shouldStream(true, false, true))
        assertTrue(RootTrafficSamplingPolicy.shouldStream(true, false, false))
    }

    @Test fun firstNativeSampleAlreadyMeasuresAFreshSecond() {
        val on = VpnTrafficScreenState(true)
        assertTrue(RootTrafficSamplingPolicy.canPublishRate(on, null, on, true))
        assertFalse(RootTrafficSamplingPolicy.canPublishRate(on, null, on, false))
    }

    @Test fun screenTransitionRequiresAnotherSampleOnRetainedStream() {
        val on = VpnTrafficScreenState(true)
        val off = on.changed(false)
        val wake = off.changed(true)
        assertFalse(RootTrafficSamplingPolicy.canPublishRate(wake, null, on, true))
        assertFalse(RootTrafficSamplingPolicy.canPublishRate(wake, on.generation, on, true))
        assertFalse(RootTrafficSamplingPolicy.canPublishRate(off, off.generation, off, true))
        assertTrue(RootTrafficSamplingPolicy.canPublishRate(wake, wake.generation, on, true))
    }

    @Test fun waitingAndStoppedNeverSample() {
        for (interactive in listOf(true, false))
            for (totals in listOf(true, false))
                assertFalse(RootTrafficSamplingPolicy.shouldStream(false, interactive, totals))
    }
}
