package com.niefigger.hub.subscription.http

/** Conservative, exact-origin defaults for new subscriptions only. */
internal object SubscriptionDeviceDefaults {
    private val knownOrigins = setOf("https://riseadd.in:443")

    fun recommended(link: String): Boolean =
        SubscriptionRequestOptions.origin(link) in knownOrigins

    /** Caller preserves explicit manual choices and all existing groups. */
    fun onSourceChanged(previous: String, next: String, current: Boolean): Boolean {
        val wasKnown = recommended(previous)
        val isKnown = recommended(next)
        return if (wasKnown != isKnown) isKnown else current
    }
}
