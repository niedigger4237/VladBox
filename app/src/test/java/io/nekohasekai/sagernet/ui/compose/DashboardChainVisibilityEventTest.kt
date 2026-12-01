package io.nekohasekai.sagernet.ui.compose

import io.nekohasekai.sagernet.bg.BaseService
import org.junit.Assert.*
import org.junit.Test

class DashboardChainVisibilityEventTest {
    @Test fun sameSessionConnectedEventInvalidatesChainVisibilityButSpeedDoesNot() {
        val model = ConnectionViewModel()
        model.updateServiceState(BaseService.State.Connected, 42L)
        val first = model.state.value.chainVisibilityRevision
        model.updateSpeed("1", "2", 1, 2, 42L, 1000L)
        assertEquals(first, model.state.value.chainVisibilityRevision)
        model.updateServiceState(BaseService.State.Connected, 42L)
        assertNotEquals(first, model.state.value.chainVisibilityRevision)
        assertEquals(42L, model.state.value.trafficSessionId)
        val second = model.state.value.chainVisibilityRevision
        model.updateServiceState(BaseService.State.Stopped)
        assertEquals(0L, model.state.value.trafficSessionId)
        assertNotEquals(second, model.state.value.chainVisibilityRevision)
    }
}
