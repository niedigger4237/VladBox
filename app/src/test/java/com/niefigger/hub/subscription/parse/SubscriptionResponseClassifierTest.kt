package com.niefigger.hub.subscription.parse

import com.niefigger.hub.subscription.error.SubscriptionError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionResponseClassifierTest {
    @Test fun blankAndHtmlResponsesAreDistinct() {
        for (body in listOf("", " \n\t", "\uFEFF \n"))
            assertEquals(SubscriptionError.EMPTY_RESPONSE, SubscriptionResponseClassifier.problem(body))
        for (body in listOf("<!DOCTYPE html><html>", " \uFEFF <HTML lang=\"en\">", "<body>fixture", "<head>"))
            assertEquals(SubscriptionError.HTML_RESPONSE, SubscriptionResponseClassifier.problem(body))
    }

    @Test fun ordinaryFormatsRemainWithExistingParser() {
        for (body in listOf("vless://fixture", "Wg==", "{\"outbounds\":[]}", "proxies:", "[Interface]", "vless://fixture#<html>"))
            assertNull(SubscriptionResponseClassifier.problem(body))
    }

    @Test fun onlyDirectExplicitAccessDenialsAreRecognized() {
        assertEquals(SubscriptionError.RESPONSE_TOO_LARGE,
            SubscriptionError.fromTransportMessage("HTTP response exceeds size limit"))
        assertEquals(SubscriptionError.HTTP_FAILURE,
            SubscriptionError.fromTransportMessage("HTTP 500: HTTP response exceeds size limit"))
        for (message in listOf("HTTP 401 Unauthorized: fixture", "HTTP 403 Forbidden", "HTTP 403"))
            assertEquals(SubscriptionError.ACCESS_DENIED, SubscriptionError.fromTransportMessage(message))
        for (message in listOf(null, "HTTP 500 Server Error: HTTP 403 Forbidden", "h3: HTTP 403 Forbidden", "timeout"))
            assertEquals(SubscriptionError.HTTP_FAILURE, SubscriptionError.fromTransportMessage(message))
    }
}
