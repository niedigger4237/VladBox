package com.niefigger.hub.subscription.parse

import com.niefigger.hub.subscription.error.SubscriptionError

/** Identify only obvious response errors; leave valid format dispatch unchanged. */
internal object SubscriptionResponseClassifier {
    private val htmlStart = Regex(
        """^(?:<!doctype\s+html(?:\s|>)|<html(?:\s|>)|<head(?:\s|>)|<body(?:\s|>))""",
        RegexOption.IGNORE_CASE,
    )

    fun problem(body: String): SubscriptionError? {
        val normalized = body.trim().removePrefix("\uFEFF").trimStart()
        if (normalized.isBlank()) return SubscriptionError.EMPTY_RESPONSE
        if (htmlStart.containsMatchIn(normalized)) return SubscriptionError.HTML_RESPONSE
        return null
    }
}
