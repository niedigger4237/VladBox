package com.niefigger.hub.ui.compose

import com.niefigger.hub.service.traffic.DashboardTrafficSample
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ConnectionUiState(
    val status: String = "",
    val mode: String = "",
    val tx: String = "",
    val rx: String = "",
    val connected: Boolean = false,
    val txBytes: Long = 0,
    val rxBytes: Long = 0,
    val trafficHistory: List<DashboardTrafficSample> = emptyList(),
    val trafficSessionId: Long = 0L,
    val chainVisibilityRevision: Long = 0L,
    val lastSpeedSampleMs: Long = 0L,
    val serviceState: com.niefigger.hub.bg.BaseService.State = com.niefigger.hub.bg.BaseService.State.Stopped
)

class ConnectionViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(ConnectionUiState())
    val state = mutableState.asStateFlow()
    internal val dashboardCache = com.niefigger.hub.ui.dashboard.DashboardSessionCache()
    internal val dashboardTabs = com.niefigger.hub.ui.dashboard.DashboardTabState()

    fun updateServiceState(value: com.niefigger.hub.bg.BaseService.State, sessionId: Long = 0L) {
        dashboardCache.setSession(if (value.connected) sessionId else 0L)
        dashboardTabs.setSession(if (value.connected) sessionId else 0L)
        mutableState.update { ConnectionStateReducer.serviceState(it, value, sessionId) }
    }
    fun restoreTrafficHistory(sessionId: Long, packed: LongArray) {
        val now = android.os.SystemClock.elapsedRealtime()
        mutableState.update { ConnectionStateReducer.restoreHistory(it, sessionId, packed, now) }
    }

    fun expireSpeed(sessionId: Long, cutoff: Long) {
        mutableState.update { ConnectionStateReducer.expireSpeed(it, sessionId, cutoff) }
    }

    fun updateStatus(value: String) { mutableState.update { it.copy(status = value) } }
    fun updateMode(value: String) { mutableState.update { it.copy(mode = value) } }
    fun updateConnected(value: Boolean) { mutableState.update { it.copy(connected = value) } }
    fun updateSpeed(tx: String, rx: String, txBytes: Long = 0, rxBytes: Long = 0,
                    sessionId: Long = 0L, sampledAtMs: Long = 0L, rateValid: Boolean = true) {
        mutableState.update { ConnectionStateReducer.speed(it, tx, rx, txBytes, rxBytes, sessionId, sampledAtMs, rateValid) }
    }
}
