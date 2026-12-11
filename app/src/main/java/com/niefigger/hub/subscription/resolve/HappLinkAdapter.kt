package com.niefigger.hub.subscription.resolve

import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.subscriptionFailure
import com.niefigger.hub.subscription.parse.HappKeyProvider
import com.niefigger.hub.subscription.parse.HappSubscriptionLink

/** Decode only with explicitly supplied authorized keys. No network fallback. */
internal class HappLinkAdapter(
    private val keys: HappKeyProvider = HappKeyProvider.None,
) : SubscriptionLinkAdapter {
    override val label: String = "Happ"

    override fun recognizes(link: String): Boolean = HappSubscriptionLink.recognizes(link)

    override fun resolve(link: String): String = when (val result = HappSubscriptionLink.parse(link, keys)) {
        is HappSubscriptionLink.Result.Url -> result.value
        HappSubscriptionLink.Result.Encrypted ->
            throw subscriptionFailure(SubscriptionError.HAPP_ENCRYPTED_UNAVAILABLE)
        HappSubscriptionLink.Result.Invalid ->
            throw subscriptionFailure(SubscriptionError.HAPP_INVALID_LINK)
    }
}
