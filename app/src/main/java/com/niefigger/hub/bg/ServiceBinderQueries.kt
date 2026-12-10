package com.niefigger.hub.bg

import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.bg.root.RootHealth

/** Read-only Binder snapshots. Callers retain their original thread and event timing. */
internal fun readSelectorSessionId(data: BaseService.Data?): Long =
    data?.takeIf { it.state == State.Connected && !it.destroyed }?.selectorSessionId ?: 0L

internal fun readDashboardSessionState(data: BaseService.Data?): LongArray {
    val owner = data
    val state = owner?.state ?: State.Idle
    val id = owner?.takeIf { state.connected && !it.destroyed }?.selectorSessionId ?: 0L
    return longArrayOf(state.ordinal.toLong(), id, android.os.SystemClock.elapsedRealtimeNanos())
}

internal fun readServiceControlSnapshot(data: BaseService.Data?): LongArray {
    val owner = data?.takeUnless { it.destroyed }
    return longArrayOf(
        (owner?.state ?: State.Idle).ordinal.toLong(),
        (owner?.rootHealth ?: RootHealth.UNKNOWN).ordinal.toLong(),
        android.os.SystemClock.elapsedRealtimeNanos()
    )
}

internal fun readDashboardTrafficHistory(data: BaseService.Data?, sessionId: Long): LongArray {
    val current = data?.takeIf { it.state == State.Connected && !it.destroyed &&
        it.selectorSessionId == sessionId && sessionId != 0L }
    return current?.trafficHistory?.snapshot(sessionId, android.os.SystemClock.elapsedRealtime())
        ?: LongArray(0)
}

internal fun readServicePssBytes(): Long {
    // Measure the service's own address space on the Binder thread.
    // Android throttles ActivityManager queries for other processes.
    if (android.os.Binder.getCallingPid() == android.os.Process.myPid()) return -1L
    return runCatching {
        val info = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(info)
        info.totalPss.toLong().takeIf { it > 0 }?.times(1024) ?: -1L
    }.getOrDefault(-1L)
}
