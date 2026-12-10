package com.niefigger.hub.service.traffic

/** A generation identifies an uninterrupted interactive interval. */
internal data class VpnTrafficScreenState(val interactive: Boolean, val generation: Long = 0L) {
    fun changed(next: Boolean): VpnTrafficScreenState =
        if (next == interactive) this else VpnTrafficScreenState(next, generation + 1L)

    fun canPublishRate(previousGeneration: Long?): Boolean =
        interactive && previousGeneration == generation
}
