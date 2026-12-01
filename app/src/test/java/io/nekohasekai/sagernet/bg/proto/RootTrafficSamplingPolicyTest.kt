package io.nekohasekai.sagernet.bg.proto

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

    @Test fun waitingAndStoppedNeverSample() {
        for (interactive in listOf(true, false))
            for (totals in listOf(true, false))
                assertFalse(RootTrafficSamplingPolicy.shouldStream(false, interactive, totals))
    }
}
