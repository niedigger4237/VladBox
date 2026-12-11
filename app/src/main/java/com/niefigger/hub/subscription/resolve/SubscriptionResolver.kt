package com.niefigger.hub.subscription.resolve

import com.niefigger.hub.subscription.parse.HappSubscriptionLink

/**
 * Resolves a known subscription source before acquisition. This is not a
 * profile parser and performs no I/O. Unwrapped sources are preserved exactly.
 */
internal object SubscriptionResolver {
    fun isHappLink(link: String): Boolean = HappSubscriptionLink.recognizes(link)

    fun resolve(link: String): String =
        if (isHappLink(link)) HappSubscriptionLink.resolve(link) else link
}
