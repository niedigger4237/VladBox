package com.niefigger.hub.bg.root

import com.niefigger.hub.bg.BaseService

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
        armed && health == RootHealth.INACTIVE &&
            (phase == "paused" || (phase == "stopped" && (monitorOnly || fullCycle)))

    /** Android projection of an already armed policy; never starts/stops the native core. */
    fun observedTransition(current: BaseService.State, health: RootHealth): BaseService.State? = when {
        (health == RootHealth.INACTIVE || health == RootHealth.CYCLE_FAILED) &&
            current == BaseService.State.Connected -> BaseService.State.Waiting
        health == RootHealth.RUNNING && current == BaseService.State.Waiting -> BaseService.State.Connected
        else -> null
    }
}
