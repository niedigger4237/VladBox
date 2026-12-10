package com.niefigger.hub.service.traffic

/** Do not suspend a delta-only stream: missed deltas cannot be reconstructed. */
internal object RootTrafficSamplingPolicy {
    fun shouldStream(connected: Boolean, interactive: Boolean, totalsAvailable: Boolean): Boolean =
        connected && (interactive || !totalsAvailable)

    /** The patched native endpoint measures from stream creation until its
     * first one-second tick. If a screen transition crossed that interval,
     * or a legacy endpoint has no verified totals, require another sample. */
    fun canPublishRate(screen: VpnTrafficScreenState, previousSampleGeneration: Long?,
                       openedScreen: VpnTrafficScreenState, hasTotals: Boolean): Boolean =
        screen.canPublishRate(previousSampleGeneration) ||
            (previousSampleGeneration == null && hasTotals && screen.interactive && openedScreen == screen)
}
