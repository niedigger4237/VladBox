package com.niefigger.hub.service.traffic

import org.junit.Assert.*
import org.junit.Test

class VpnTrafficScreenStateTest {
    @Test fun duplicateScreenEventDoesNotInvalidateRate() {
        val on = VpnTrafficScreenState(true)
        assertEquals(on, on.changed(true))
        assertTrue(on.canPublishRate(on.generation))
    }

    @Test fun rapidOffOnInvalidatesPreSleepRate() {
        val before = VpnTrafficScreenState(true)
        val off = before.changed(false)
        val resumed = off.changed(true)
        assertFalse(off.canPublishRate(before.generation))
        assertFalse(resumed.canPublishRate(before.generation))
        assertTrue(resumed.canPublishRate(resumed.generation))
    }

    @Test fun firstSampleIsOnlyABaseline() {
        assertFalse(VpnTrafficScreenState(true).canPublishRate(null))
        assertFalse(VpnTrafficScreenState(false).canPublishRate(0L))
    }
}
