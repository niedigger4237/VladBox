package com.niefigger.hub.bg.root

/** Retry policy: an initial snapshot alone does not prove a healthy stream.
 * Back off on short-lived connections while keeping terminal confirmation fast. */
internal object RootWatchRetryPolicy {
    const val LEASE_SECONDS = 300L
    const val INITIAL_TIMEOUT_MS = 8_000L
    const val QUIET_TIMEOUT_MS = (LEASE_SECONDS + 10L) * 1000L
    const val MIN_RETRY_MS = 2_000L
    const val MAX_RETRY_MS = 60_000L
    private const val STABLE_MS = 30_000L

    fun canWatch(pid: Int): Boolean = pid > 0

    fun retryAfter(previous: Long, received: Boolean, durationMs: Long,
                   serviceControlArmed: Boolean = true): Long =
        if (received && durationMs >= STABLE_MS) MIN_RETRY_MS
        else (previous * 2).coerceIn(
            if (serviceControlArmed) MIN_RETRY_MS else 10_000L, MAX_RETRY_MS)

    // Keep responsive native policy transitions and independent terminal
    // confirmation. Without Service Control, fallback must not increase
    // the old stable ten-second status cadence when watch is unavailable.
    fun statusInterval(state: RootHealth, serviceControlArmed: Boolean = true): Long =
        when (state) {
            RootHealth.ABSENT, RootHealth.FAILED, RootHealth.TRANSITIONING -> 2_000L
            else -> if (serviceControlArmed) 5_000L else 10_000L
        }
}
