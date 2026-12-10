package com.niefigger.hub.ui.compose

import com.niefigger.hub.service.traffic.DashboardTrafficHistory

/** Pure state transitions; ViewModel retains flow, clock and dashboard cache ownership. */
internal object ConnectionStateReducer {
    fun serviceState(it: ConnectionUiState, value: com.niefigger.hub.bg.BaseService.State, sessionId: Long): ConnectionUiState {
        val current = if (value.connected) sessionId else 0L
        // The service also emits Connected for accepted selector hot switches.
        // Keep an event revision even when the traffic session stays the same.
        val revision = it.chainVisibilityRevision + 1
        return if (!DashboardTrafficHistory.sameSession(it.trafficSessionId, current))
            it.copy(serviceState = value, trafficSessionId = current, trafficHistory = emptyList(),
                txBytes = 0, rxBytes = 0, tx = "", rx = "", lastSpeedSampleMs = 0L,
                chainVisibilityRevision = revision)
        else it.copy(serviceState = value, chainVisibilityRevision = revision)
    }

    fun restoreHistory(it: ConnectionUiState, sessionId: Long, packed: LongArray, now: Long): ConnectionUiState {
        return if (!it.serviceState.connected || !DashboardTrafficHistory.sameSession(it.trafficSessionId, sessionId)) it
        else it.copy(trafficHistory = DashboardTrafficHistory.merge(it.trafficHistory, packed, now))
    }

    fun expireSpeed(it: ConnectionUiState, sessionId: Long, cutoff: Long): ConnectionUiState {
        return if (it.trafficSessionId == sessionId && it.lastSpeedSampleMs < cutoff)
            it.copy(tx = "", rx = "", txBytes = 0, rxBytes = 0)
        else it
    }

    fun speed(
        it: ConnectionUiState, tx: String, rx: String, txBytes: Long, rxBytes: Long,
        sessionId: Long, sampledAtMs: Long, rateValid: Boolean,
    ): ConnectionUiState {
        return if (!it.serviceState.connected) {
            // The local StatsBar reset is allowed; delayed service samples are not.
            if (sessionId == 0L) it.copy(tx = tx, rx = rx, txBytes = 0, rxBytes = 0) else it
        } else if (DashboardTrafficHistory.accepts(it.trafficSessionId, sessionId,
                it.lastSpeedSampleMs, sampledAtMs)) {
            if (!rateValid) return it.copy(tx = "", rx = "", txBytes = 0, rxBytes = 0,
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
