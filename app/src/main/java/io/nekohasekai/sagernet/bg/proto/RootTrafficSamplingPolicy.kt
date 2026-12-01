package io.nekohasekai.sagernet.bg.proto

/** Do not suspend a delta-only stream: missed deltas cannot be reconstructed. */
internal object RootTrafficSamplingPolicy {
    fun shouldStream(connected: Boolean, interactive: Boolean, totalsAvailable: Boolean): Boolean =
        connected && (interactive || !totalsAvailable)
}
