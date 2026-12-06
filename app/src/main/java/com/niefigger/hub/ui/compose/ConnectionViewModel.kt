package com.niefigger.hub.ui.compose

import com.niefigger.hub.bg.traffic.DashboardTrafficHistory
import com.niefigger.hub.bg.traffic.DashboardTrafficSample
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
    internal val dashboardCache = com.niefigger.hub.ui.DashboardSessionCache()
    internal val dashboardTabs = com.niefigger.hub.ui.DashboardTabState()

    fun updateServiceState(value: com.niefigger.hub.bg.BaseService.State, sessionId: Long = 0L) {
        dashboardCache.setSession(if (value.connected) sessionId else 0L)
        dashboardTabs.setSession(if (value.connected) sessionId else 0L)
        mutableState.update {
            val current = if (value.connected) sessionId else 0L
            // The service also emits Connected for accepted selector hot switches.
            // Keep an event revision even when the traffic session stays the same.
            val revision = it.chainVisibilityRevision + 1
            if (!DashboardTrafficHistory.sameSession(it.trafficSessionId, current))
                it.copy(serviceState = value, trafficSessionId = current, trafficHistory = emptyList(),
                    txBytes = 0, rxBytes = 0, tx = "", rx = "", lastSpeedSampleMs = 0L,
                    chainVisibilityRevision = revision)
            else it.copy(serviceState = value, chainVisibilityRevision = revision)
        }
    }
    fun restoreTrafficHistory(sessionId: Long, packed: LongArray) {
        val now = android.os.SystemClock.elapsedRealtime()
        mutableState.update {
            if (!it.serviceState.connected || !DashboardTrafficHistory.sameSession(it.trafficSessionId, sessionId)) it
            else it.copy(trafficHistory = DashboardTrafficHistory.merge(it.trafficHistory, packed, now))
        }
    }

    fun expireSpeed(sessionId: Long, cutoff: Long) {
        mutableState.update {
            if (it.trafficSessionId == sessionId && it.lastSpeedSampleMs < cutoff)
                it.copy(tx = "", rx = "", txBytes = 0, rxBytes = 0)
            else it
        }
    }

    fun updateStatus(value: String) { mutableState.update { it.copy(status = value) } }
    fun updateMode(value: String) { mutableState.update { it.copy(mode = value) } }
    fun updateConnected(value: Boolean) { mutableState.update { it.copy(connected = value) } }
    fun updateSpeed(tx: String, rx: String, txBytes: Long = 0, rxBytes: Long = 0,
                    sessionId: Long = 0L, sampledAtMs: Long = 0L, rateValid: Boolean = true) {
        mutableState.update {
            if (!it.serviceState.connected) {
                // The local StatsBar reset is allowed; delayed service samples are not.
                if (sessionId == 0L) it.copy(tx = tx, rx = rx, txBytes = 0, rxBytes = 0) else it
            } else if (DashboardTrafficHistory.accepts(it.trafficSessionId, sessionId,
                    it.lastSpeedSampleMs, sampledAtMs)) {
                if (!rateValid) return@update it.copy(tx = "", rx = "", txBytes = 0, rxBytes = 0,
                    lastSpeedSampleMs = sampledAtMs)
                // A resume snapshot may already contain this sample. Update the
                // formatted speed independently, without appending it twice.
                val history = if (DashboardTrafficHistory.accepts(it.trafficSessionId, sessionId,
                    it.trafficHistory.lastOrNull()?.elapsedMs, sampledAtMs))
                    DashboardTrafficHistory.append(it.trafficHistory, sampledAtMs, rxBytes, txBytes)
                else it.trafficHistory
                it.copy(tx = tx, rx = rx, txBytes = txBytes, rxBytes = rxBytes,
                    lastSpeedSampleMs = sampledAtMs, trafficHistory = history)
            } else it
        }
    }
}
