package com.niefigger.hub.subscription.schedule

/** WorkManager uses minutes for periodic work and seconds for the first delay.
 * Evaluate each subscription against its own interval, using Long arithmetic. */
internal object SubscriptionSchedulePolicy {
    data class Entry(val minutes: Int, val lastUpdatedSeconds: Long)
    data class Schedule(val intervalMinutes: Long, val initialDelaySeconds: Long)

    private fun interval(entry: Entry): Long = entry.minutes.toLong().coerceAtLeast(15L)

    private fun remaining(entry: Entry, nowSeconds: Long): Long {
        if (entry.lastUpdatedSeconds <= 0L) return 0L
        val period = interval(entry) * 60L
        // A wall-clock rollback must not defer refresh indefinitely.
        val age = (nowSeconds - entry.lastUpdatedSeconds).coerceAtLeast(0L)
        return (period - age).coerceAtLeast(0L)
    }

    fun isDue(entry: Entry, nowSeconds: Long): Boolean = remaining(entry, nowSeconds) == 0L

    fun schedule(entries: List<Entry>, nowSeconds: Long): Schedule? =
        if (entries.isEmpty()) null else Schedule(
            entries.minOf(::interval),
            entries.minOf { remaining(it, nowSeconds) }
        )
}
