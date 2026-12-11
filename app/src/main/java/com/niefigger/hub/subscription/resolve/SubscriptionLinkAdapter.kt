package com.niefigger.hub.subscription.resolve

/** A local subscription wrapper adapter, not an HTTP client or profile parser. */
internal interface SubscriptionLinkAdapter {
    val label: String
    fun recognizes(link: String): Boolean
    fun resolve(link: String): String

    fun prepareImport(link: String): SubscriptionImportSource =
        SubscriptionImportSource(resolve(link), label)
}

/** Stored source may retain a wrapper. Never include credentials in toString. */
internal class SubscriptionImportSource(
    val storedLink: String,
    val label: String,
    val name: String? = null,
    val experimental: Boolean = false,
)
