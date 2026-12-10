package com.niefigger.hub.ui.compose

import com.niefigger.hub.service.traffic.DashboardTrafficHistory
import com.niefigger.hub.service.traffic.DashboardTrafficSample
import com.niefigger.hub.bg.BaseService
import org.junit.Assert.*
import org.junit.Test

class ConnectionTrafficResumeTest {
    @Test fun wakeBaselineDoesNotBecomeAZeroRateSample() {
        val model = ConnectionViewModel()
        model.updateServiceState(BaseService.State.Connected, 10L)
        model.updateSpeed("up", "down", 10, 20, 10L, 1000L)
        model.updateSpeed("zero", "zero", 0, 0, 10L, 9000L, rateValid = false)
        assertEquals(listOf(DashboardTrafficSample(1000L, 20, 10)), model.state.value.trafficHistory)
        assertEquals("", model.state.value.rx)
        model.updateSpeed("up", "down", 30, 40, 10L, 10000L)
        assertEquals(listOf(1, 1), DashboardTrafficHistory.segments(model.state.value.trafficHistory).map { it.size })
    }

    @Test fun genuineZeroIsStillRecorded() {
        val model = ConnectionViewModel()
        model.updateServiceState(BaseService.State.Connected, 10L)
        model.updateSpeed("zero", "zero", 0, 0, 10L, 1000L)
        assertEquals(listOf(DashboardTrafficSample(1000L, 0, 0)), model.state.value.trafficHistory)
    }

    @Test fun staleWakeBaselineCannotOverwriteReplacementProfile() {
        val model = ConnectionViewModel()
        model.updateServiceState(BaseService.State.Connected, 10L)
        model.updateServiceState(BaseService.State.Connected, 11L)
        model.updateSpeed("new up", "new down", 30, 40, 11L, 10000L)
        model.updateSpeed("old", "old", 0, 0, 10L, 11000L, rateValid = false)
        assertEquals("new down", model.state.value.rx)
        assertEquals(listOf(DashboardTrafficSample(10000L, 40, 30)), model.state.value.trafficHistory)
    }

    @Test fun delayedRateBeforeBaselineIsRejected() {
        val model = ConnectionViewModel()
        model.updateServiceState(BaseService.State.Connected, 10L)
        model.updateSpeed("zero", "zero", 0, 0, 10L, 9000L, rateValid = false)
        model.updateSpeed("old", "old", 1, 2, 10L, 8000L)
        assertTrue(model.state.value.trafficHistory.isEmpty())
    }
}
