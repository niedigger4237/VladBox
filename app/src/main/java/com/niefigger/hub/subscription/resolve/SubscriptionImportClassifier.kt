package com.niefigger.hub.subscription.resolve

import okhttp3.HttpUrl

/** Admission policy only: classification never resolves a link or performs I/O. */
internal object SubscriptionImportClassifier {
    fun isExplicitSubscription(link: String): Boolean =
        link.startsWith("clash://install-config?") ||
            link.startsWith("clash://install-config/?") ||
            link.startsWith("sn://subscription?") ||
            SubscriptionResolver.recognizes(link)

    // Preserve the historical Android intent admission for Clash and SN.
    fun isSubscriptionIntent(link: String, scheme: String?, host: String?): Boolean =
        (scheme == "sn" && host == "subscription") ||
            scheme == "clash" || SubscriptionResolver.recognizes(link)

    /** Called only after an HTTP(S) candidate failed existing proxy parsing. */
    fun wrapHttpCandidate(link: String): String =
        HttpUrl.Builder()
            .scheme("https")
            .host("install-config")
            .addQueryParameter("url", link)
            .build()
            .toString()
            .replaceFirst("https://", "clash://")
}
