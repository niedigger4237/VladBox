package com.niefigger.hub.bg.proto

import com.niefigger.hub.bg.root.RootUnderlayAdmission
import com.niefigger.hub.bg.root.RootUnderlayIdentity
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Serial delivery in the caller's existing underlay observer coroutine. */
internal suspend fun deliverRootUnderlayRecoveryHint(
    change: RootUnderlayIdentity.Change, underlay: RootUnderlayAdmission.Observation,
    currentSession: () -> Long?, corePid: () -> Int?,
) {
    val observer = com.niefigger.hub.bg.root.RootUnderlayObserver
    Logs.i("ROOT underlay: " + observer.describe(change.previous) + " -> " +
        observer.describe(change.current))
    if (change.requestsRescan) {
        // The observer owns one serial, cancellable sender. The
        // core only schedules its existing native monitor.
        val session = withContext(Dispatchers.Main.immediate) {
            currentSession()
        }
        if (session != null) {
            val pid = corePid()
            val current = withContext(Dispatchers.Main.immediate) {
                currentSession() == session
            }
            if (pid != null && current) {
                val sequence = android.os.SystemClock.elapsedRealtimeNanos()
                val applied = runCatching { RootRecoveryPower.sendUnderlay(pid, sequence, underlay.sameInterfaceHint(change)) }.getOrDefault(false)
                if (applied) Logs.i("ROOT underlay: native rescan hint accepted")
            }
        }
    }
}
