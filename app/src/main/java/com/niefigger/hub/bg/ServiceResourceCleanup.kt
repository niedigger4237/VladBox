package com.niefigger.hub.bg

import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
import com.niefigger.hub.net.DefaultNetworkListener

/** Release the existing service's resources without changing its virtual lifecycle hooks. */
internal fun BaseService.Interface.releaseSessionProcesses() {
    data.userSelectionJob?.cancel()
    data.userSelectionJob = null
    data.networkReconnectJob?.cancel()
    data.networkReconnectJob = null
    val listener = data.networkListenerKey
    data.networkListenerKey = null
    if (listener != null) runOnDefaultDispatcher {
        DefaultNetworkListener.stop(listener)
    }
    try {
        data.proxy?.close()
    } finally {
        val lock = wakeLock
        wakeLock = null
        if (lock?.isHeld == true) lock.release()
    }
}

internal fun BaseService.Interface.releaseSessionNotification() {
    val notification = data.notification
    data.notification = null
    try { notification?.destroy() } catch (e: Exception) { Logs.w(e) }
}

internal fun BaseService.Interface.releaseDestroyedSession(deferProcessCleanup: Boolean) {
    data.selectorSessionId = 0L
    data.trafficHistory.setSession(0L)
    data.restartAfterStop = false
    data.nextRootStartWaiting = null
    data.nextRootPolicyHandoff = null
    data.userSelectionJob?.cancel()
    data.userSelectionJob = null
    data.networkReconnectJob?.cancel()
    data.networkReconnectJob = null
    data.connectingJob?.cancel()
    removeServiceNotification()
    releaseServiceReceiver()
    if (ProcessRuntimeState.baseService === this) ProcessRuntimeState.baseService = null
    if (ProcessRuntimeState.vpnService === this) ProcessRuntimeState.vpnService = null
    if (!deferProcessCleanup && data.proxy != null) {
        try { killProcesses() } catch (e: Exception) { Logs.w(e) }
        data.proxy = null
    }
    data.changeState(State.Stopped)
    data.binder.close()
}
