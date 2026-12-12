package com.niefigger.hub.subscription.http

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal class SubscriptionBodyTooLarge : IllegalArgumentException("Subscription response exceeds size limit")

internal object SubscriptionBodyLimit {
    const val MAX_BYTES = 12 * 1024 * 1024

    /** Bound local sources as bytes, not UTF-16 characters. Caller owns stream. */
    fun read(input: InputStream, limit: Int = MAX_BYTES, checkActive: () -> Unit = {}): String {
        require(limit in 1..MAX_BYTES)
        val output = ByteArrayOutputStream(minOf(limit, 8192))
        val buffer = ByteArray(8192)
        while (true) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            if (count < 0) break
            if (count > limit - output.size()) throw SubscriptionBodyTooLarge()
            output.write(buffer, 0, count)
        }
        checkActive()
        return output.toString(Charsets.UTF_8.name())
    }
}
