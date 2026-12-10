package com.niefigger.hub.util.diagnostics

/** Limit automatic recovery, not manual launches. Keep crash reports intact. */
internal object CrashRebirthPolicy {
    private const val WINDOW_MS = 60_000L
    fun allow(now: Long, previous: Long?): Boolean =
        previous == null || now < previous || now - previous >= WINDOW_MS
}
