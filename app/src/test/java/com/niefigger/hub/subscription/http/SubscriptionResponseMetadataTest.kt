package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionResponseMetadataTest {
    @Test fun generatedNameUsesEncodedFilenameAfterUsageHeader() {
        val subscription = SubscriptionBean()
        val group = ProxyGroup(name = "Subscription #1", subscription = subscription)
        val headers = mutableListOf<String>()
        SubscriptionResponseMetadata.apply(group, subscription) {
            headers.add(it)
            when (it) {
                "Subscription-Userinfo" -> "upload=10; download=20; total=100"
                "content-disposition" -> {
                    assertEquals("upload=10; download=20; total=100", subscription.subscriptionUserinfo)
                    "attachment; filename*=UTF-8''My%20Provider"
                }
                else -> error("Unexpected header: $it")
            }
        }
        assertEquals(listOf("Subscription-Userinfo", "content-disposition"), headers)
        assertEquals("My Provider", group.name)
        assertSame(subscription, group.subscription)
    }

    @Test fun customAndNullNamesNeverReadOptionalFilename() {
        for (name in listOf("Custom group", null, "", "subscription #1")) {
            val subscription = SubscriptionBean().apply { subscriptionUserinfo = "old" }
            val group = ProxyGroup(name = name)
            val headers = mutableListOf<String>()
            SubscriptionResponseMetadata.apply(group, subscription) {
                headers.add(it)
                assertEquals("Subscription-Userinfo", it)
                ""
            }
            assertEquals(listOf("Subscription-Userinfo"), headers)
            assertEquals("", subscription.subscriptionUserinfo)
            assertEquals(name, group.name)
        }
    }

    @Test fun unsupportedAndBlankFilenameKeepGeneratedName() {
        for (header in listOf("", "   ", "attachment; filename=plain.txt", "attachment; filename*=UTF-8''%20")) {
            val group = ProxyGroup(name = "Subscription #2")
            val subscription = SubscriptionBean()
            SubscriptionResponseMetadata.apply(group, subscription) {
                if (it == "Subscription-Userinfo") "total=100" else header
            }
            assertEquals("Subscription #2", group.name)
            assertEquals("total=100", subscription.subscriptionUserinfo)
        }
    }

    @Test fun malformedEncodedFilenamePropagatesAfterUsageMutation() {
        val group = ProxyGroup(name = "Subscription #3")
        val subscription = SubscriptionBean().apply { subscriptionUserinfo = "old" }
        val failure = runCatching {
            SubscriptionResponseMetadata.apply(group, subscription) {
                if (it == "Subscription-Userinfo") "new" else "attachment; filename*=UTF-8''%ZZ"
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("new", subscription.subscriptionUserinfo)
        assertEquals("Subscription #3", group.name)
    }
}
