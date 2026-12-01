package io.nekohasekai.sagernet.bg.root

import io.nekohasekai.sagernet.bg.BaseService

/** Pure restart/readiness decisions. The Android service owns serialization;
 * native Service Control remains the sole owner of automated traffic cycles. */
internal object RootLifecyclePolicy {
    fun restartWaiting(state: BaseService.State, initial: Boolean?): Boolean? = when (state) {
        BaseService.State.Waiting -> true
        BaseService.State.Connected -> false
        BaseService.State.Connecting -> initial
        else -> null
    }

    // Native observation takes precedence over delayed Android UI state.
    fun verifiedRestartWaiting(health: RootHealth): Boolean? = when (health) {
        RootHealth.RUNNING -> false
        RootHealth.INACTIVE, RootHealth.CYCLE_FAILED -> true
        else -> null
    }

    fun canRestart(waiting: Boolean?, hasStartRule: Boolean, sameService: Boolean): Boolean =
        sameService && (waiting != true || hasStartRule)

    fun readyWaiting(monitorOnly: Boolean, armed: Boolean, health: RootHealth, phase: String?,
                     fullCycle: Boolean = false): Boolean =
        health == RootHealth.INACTIVE &&
            (monitorOnly || (armed && (phase == "paused" || (fullCycle && phase == "stopped"))))
}
