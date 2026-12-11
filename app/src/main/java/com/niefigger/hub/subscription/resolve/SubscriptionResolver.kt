package com.niefigger.hub.subscription.resolve

/**
 * Resolves known subscription wrappers before acquisition. No I/O is
 * performed over the network; ordinary subscription and content sources pass through exactly.
 */
internal object SubscriptionResolver {
    private val defaultAdapters: List<SubscriptionLinkAdapter> = listOf(HappLinkAdapter(useLocalKeys = true), IncyLinkAdapter())

    fun recognizes(link: String): Boolean = defaultAdapters.any { it.recognizes(link) }

    fun isHappLink(link: String): Boolean = defaultAdapters.any {
        it is HappLinkAdapter && it.recognizes(link)
    }

    fun adapterLabel(link: String): String? =
        defaultAdapters.firstOrNull { it.recognizes(link) }?.label

    fun prepareImport(link: String): SubscriptionImportSource? =
        defaultAdapters.firstOrNull { it.recognizes(link) }?.prepareImport(link)

    /** Evaluate the actual transport, including recognized provider wrappers. */
    fun isCleartext(link: String): Boolean =
        resolve(link).startsWith("http://", ignoreCase = true)

    fun resolve(link: String): String = resolve(link, defaultAdapters)

    // Explicit injection for authorized integrations and independent JVM tests.
    // No mutable global key registry or automatic credential acquisition.
    fun resolve(link: String, adapters: List<SubscriptionLinkAdapter>): String =
        adapters.firstOrNull { it.recognizes(link) }?.resolve(link) ?: link
}
