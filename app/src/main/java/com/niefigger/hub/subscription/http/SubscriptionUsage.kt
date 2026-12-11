package com.niefigger.hub.subscription.http

import java.util.Locale

/** Bounded, non-negative usage counters. Unknown or malformed fields are ignored. */
internal class SubscriptionUsage private constructor(
    val upload: Long?,
    val download: Long?,
    val total: Long?,
    val expiresAt: Long?,
    val recommendedHours: Int?,
) {
    val used: Long get() {
        val up = upload ?: 0L
        val down = download ?: 0L
        return if (Long.MAX_VALUE - up < down) Long.MAX_VALUE else up + down
    }
    val remaining: Long get() = ((total ?: 0L) - used).coerceAtLeast(0L)
    val hasTraffic: Boolean get() = upload != null || download != null || total != null

    fun encode(recommendation: Int? = recommendedHours): String = buildList {
        upload?.let { add("upload=$it") }
        download?.let { add("download=$it") }
        total?.let { add("total=$it") }
        expiresAt?.let { add("expire=$it") }
        recommendation?.let { add("nf-recommended-hours=$it") }
    }.joinToString("; ")

    companion object {
        private const val MAX_HEADER = 4096
        private const val MAX_EXPIRY = 253402300799L // year 9999

        fun recommendedHours(text: String): Int? =
            text.trim().takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }
                ?.toIntOrNull()?.takeIf { it in 1..8760 }

        fun parse(text: String?, allowLocalRecommendation: Boolean = false): SubscriptionUsage {
            val fields = mutableMapOf<String, String>()
            val duplicates = mutableSetOf<String>()
            if (text != null && text.length <= MAX_HEADER && text.none { it.isISOControl() }) {
                for (part in text.split(';')) {
                    val key = part.substringBefore('=').trim().lowercase(Locale.ROOT)
                    if ('=' !in part || key !in setOf("upload", "download", "total", "expire", "nf-recommended-hours")) continue
                    val value = part.substringAfter('=').trim()
                    if (fields.put(key, value) != null) duplicates.add(key)
                }
            }
            duplicates.forEach { fields.remove(it) }
            fun number(key: String): Long? = fields[key]?.takeIf {
                it.length in 1..19 && it.all { c -> c in '0'..'9' }
            }?.toLongOrNull()
            return SubscriptionUsage(number("upload"), number("download"), number("total"),
                number("expire")?.takeIf { it <= MAX_EXPIRY },
                if (allowLocalRecommendation) fields["nf-recommended-hours"]?.let(::recommendedHours) else null)
        }
    }
}
