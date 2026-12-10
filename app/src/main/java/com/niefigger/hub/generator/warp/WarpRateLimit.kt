package com.niefigger.hub.generator.warp

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Non-IO failure: never treat rate limiting as a broken DPI strategy. */
internal class WarpRateLimited(val retryAtMillis: Long) : IllegalStateException(
    "Cloudflare HTTP 429: too many requests. Retry after " +
        httpDateFormat().format(Date(retryAtMillis)) + "."
)

private fun httpDateFormat() = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
    timeZone = TimeZone.getTimeZone("GMT")
    isLenient = false
}

/** Process-wide cooldown shared by Direct, Local Proxy and native ByeDPI.
 * Uses API 23-compatible date parsing; does not require java.time. */
internal class WarpRateLimit(private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        val shared = WarpRateLimit()
        const val DEFAULT_DELAY_MS = 60_000L
    }

    private var until = 0L

    internal fun retryAt(value: String?, now: Long): Long? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.all { it in '0'..'9' }) {
            val seconds = raw.toLongOrNull() ?: return null
            if (seconds > (Long.MAX_VALUE - now) / 1000L) return null
            return now + seconds * 1000L
        }
        val pos = ParsePosition(0)
        val date = httpDateFormat().parse(raw, pos) ?: return null
        if (pos.index != raw.length) return null
        return date.time.coerceAtLeast(now)
    }

    @Synchronized fun check() {
        if (until > clock()) throw WarpRateLimited(until)
    }

    fun rejectIfLimited(code: Int, retryAfter: String?, method: String, log: (String) -> Unit = {}) {
        if (code != 429) return
        val now = clock()
        val retryAt = retryAt(retryAfter, now) ?: (now + DEFAULT_DELAY_MS)
        val deadline = synchronized(this) {
            until = maxOf(until, retryAt)
            until
        }
        log("Cloudflare HTTP 429 on $method; retry_at_ms=$deadline; no automatic retry")
        throw WarpRateLimited(deadline)
    }
}
