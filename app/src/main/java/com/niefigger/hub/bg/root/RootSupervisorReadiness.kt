package com.niefigger.hub.bg.root

import android.os.SystemClock
import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.Mode

internal sealed interface RootSupervisorReadiness {
    data class Ready(val waiting: Boolean, val statusResult: JsonObject?) : RootSupervisorReadiness
    data class Failed(val last: String) : RootSupervisorReadiness
}

/** Synchronous polling only; the caller retains readiness side effects and failure cleanup. */
internal fun RootDaemon.awaitRootSupervisorReadiness(
    mode: Mode, monitorOnly: Boolean, serviceHandoff: String?,
    serviceControl: JsonObject, fullServiceCycle: Boolean, owner: String, phasePattern: Regex,
    parseControlResult: (String, String) -> JsonObject?, alive: () -> Boolean,
): RootSupervisorReadiness {
    // Keep log-forward SU processes out of the readiness critical path.
    // The tailer starts at byte zero, so startup logs are still collected.
    val waitStarted = SystemClock.elapsedRealtime()
    val deadline = waitStarted + 25_000
    var last = ""
    var firstPoll = true
    while (SystemClock.elapsedRealtime() < deadline) {
        // Fast first check; keep the normal cadence and failure grace period.
        Thread.sleep(if (firstPoll) 100L else if (SystemClock.elapsedRealtime() - waitStarted < 2000L) 200L else 500L)
        firstPoll = false
        val st = status()
        last = st
        val phase = phasePattern.find(st)?.groupValues?.get(1)
        val statusResult = parseControlResult(st, "status")
        val nativeHealth = RootHealth.parse(statusResult, owner, expectedMode = mode.wire)
        val waiting = RootLifecyclePolicy.readyWaiting(monitorOnly || serviceHandoff != null,
            serviceControl.get("enabled")?.asBoolean == true, nativeHealth,
            RootHealth.snapshotPhase(statusResult),
            fullCycle = fullServiceCycle || mode == Mode.TUN)
        if (nativeHealth == RootHealth.RUNNING || waiting) {
            return RootSupervisorReadiness.Ready(waiting, statusResult)
        }
        if (nativeHealth == RootHealth.FAILED || nativeHealth == RootHealth.CYCLE_FAILED) break
        // The first fast poll can race daemon/control-socket initialization.
        // Give it the initial 2s window before interpreting stopped/no PID as failure.
        if (SystemClock.elapsedRealtime() - waitStarted >= 2000L &&
            (phase == "stopped" || !alive())) break
    }
    return RootSupervisorReadiness.Failed(last)
}
