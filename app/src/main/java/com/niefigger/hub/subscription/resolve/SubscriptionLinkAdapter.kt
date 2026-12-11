package com.niefigger.hub.subscription.resolve

/** A local subscription wrapper adapter, not an HTTP client or profile parser. */
internal interface SubscriptionLinkAdapter {
    val label: String
    fun recognizes(link: String): Boolean
    fun resolve(link: String): String
}
