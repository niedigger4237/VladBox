package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.SubscriptionFailure

/** One explicitly authorized negotiation attempt; not a provider identity detector. */
internal object SubscriptionHwidRetry {
    class Result<T>(val value: T, val enabled: Boolean)

    suspend fun <T> load(
        initiallyEnabled: Boolean,
        canRetry: () -> Boolean,
        attempt: suspend (Boolean) -> T,
    ): Result<T> {
        return try {
            Result(attempt(initiallyEnabled), initiallyEnabled)
        } catch (failure: SubscriptionFailure) {
            if (initiallyEnabled || failure.kind != SubscriptionError.UNAVAILABLE_PROFILES || !canRetry())
                throw failure
            Result(attempt(true), true)
        }
    }
}
