package com.niefigger.hub.subscription.resolve

import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.subscriptionFailure
import com.niefigger.hub.subscription.parse.IncySubscriptionLink

internal class IncyLinkAdapter : SubscriptionLinkAdapter {
    override val label: String = "INCY"

    override fun recognizes(link: String): Boolean = IncySubscriptionLink.recognizes(link)

    private fun decode(link: String): IncySubscriptionLink.Decoded =
        IncySubscriptionLink.parse(link) ?: throw subscriptionFailure(SubscriptionError.INCY_INVALID_LINK)

    override fun resolve(link: String): String = decode(link).url

    override fun prepareImport(link: String): SubscriptionImportSource {
        val decoded = decode(link)
        // Preserve the original obfuscated representation for future sharing.
        return SubscriptionImportSource(if (decoded.wrapped) link else decoded.url, label, decoded.name)
    }
}
