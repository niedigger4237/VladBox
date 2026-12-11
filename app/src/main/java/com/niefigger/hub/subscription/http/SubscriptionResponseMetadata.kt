package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.util.Util
import com.niefigger.hub.util.encoding.Base64Codec
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Metadata is optional. Invalid headers must not abort a valid refresh. */
internal object SubscriptionResponseMetadata {
    private const val MAX_TITLE = 128
    private const val MAX_HEADER = 4096

    private fun safeTitle(value: String): String? {
        if (value.length > MAX_HEADER) return null
        return value.trim().takeIf { it.isNotEmpty() && it.none { c -> c.isISOControl() } }
            ?.take(MAX_TITLE)
    }

    private fun titleHeader(value: String): String? {
        if (value.length > MAX_HEADER) return null
        val text = value.trim()
        if (!text.startsWith("base64:", true)) return safeTitle(text)
        return try {
            val encoded = text.substring(7)
            val bytes = runCatching { Base64Codec.decode(encoded) }.getOrElse { Base64Codec.decodeUrl(encoded) }
            safeTitle(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString())
        } catch (_: Exception) { null }
    }

    fun apply(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        readHeader: (String) -> String,
    ) {
        val usage = SubscriptionUsage.parse(readHeader("Subscription-Userinfo"))
        val recommendation = SubscriptionUsage.recommendedHours(readHeader("profile-update-interval"))
        // Existing persisted metadata field; never change the user's update interval.
        val metadata = usage.encode(recommendation)
        val remoteName = if (proxyGroup.name?.startsWith("Subscription #") == true) {
            titleHeader(readHeader("profile-title"))
                ?: titleHeader(readHeader("subscription-name"))
                ?: readHeader("content-disposition").takeIf { it.length <= MAX_HEADER && it.isNotBlank() }
                    ?.let { runCatching { safeTitle(Util.decodeFilename(it)) }.getOrNull() }
        } else null
        subscription.subscriptionUserinfo = metadata
        if (remoteName != null) proxyGroup.name = remoteName
    }
}
