package com.niefigger.hub.bg.proto

import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Delivery only; the caller owns the observer scope, power mutex and live session state. */
internal suspend fun deliverRootRecoveryPowerHint(
    sequence: Long, idle: Boolean, refill: Boolean,
    isCurrent: () -> Boolean, corePid: () -> Int?,
) {
    val current = withContext(Dispatchers.Main.immediate) {
        isCurrent()
    }
    if (!current) return
    val pid = corePid() ?: return
    val stillCurrent = withContext(Dispatchers.Main.immediate) {
        isCurrent()
    }
    if (!stillCurrent) return
    val applied = runCatching { RootRecoveryPower.send(pid, sequence, idle, refill) }.getOrDefault(false)
    if (applied) Logs.d("ROOT recovery: power hint applied, idle=$idle refill=$refill")
}
