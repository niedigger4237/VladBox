package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionResponseMetadataTest {
    @Test fun readIsStagedUntilApplied() {
        val subscription = SubscriptionBean().apply { subscriptionUserinfo = "old" }
        val group = ProxyGroup(name = "Subscription #1")
        val snapshot = SubscriptionResponseMetadata.read(group.name) {
            when (it) {
                "Subscription-Userinfo" -> "total=100"
                "profile-title" -> "Provider"
                else -> ""
            }
        }
        assertEquals("old", subscription.subscriptionUserinfo)
        assertEquals("Subscription #1", group.name)
        SubscriptionResponseMetadata.apply(snapshot, group, subscription)
        assertEquals("total=100", subscription.subscriptionUserinfo)
        assertEquals("Provider", group.name)
    }

    @Test fun generatedNameUsesEncodedFilenameAsLastFallback() {
        val subscription = SubscriptionBean()
        val group = ProxyGroup(name = "Subscription #1", subscription = subscription)
        val headers = mutableListOf<String>()
        SubscriptionResponseMetadata.apply(group, subscription) {
            headers.add(it)
            when (it) {
                "Subscription-Userinfo" -> "upload=10; download=20; total=100"
                "content-disposition" -> "attachment; filename*=UTF-8''My%20Provider"
                else -> ""
            }
        }
        assertEquals(listOf("Subscription-Userinfo", "profile-update-interval", "profile-title",
            "subscription-name", "content-disposition"), headers)
        assertEquals("upload=10; download=20; total=100", subscription.subscriptionUserinfo)
        assertEquals("My Provider", group.name)
        assertSame(subscription, group.subscription)
    }

    @Test fun titlePriorityAndEncodedUnicode() {
        val group = ProxyGroup(name = "Subscription #2")
        val subscription = SubscriptionBean()
        SubscriptionResponseMetadata.apply(group, subscription) {
            when (it) {
                "profile-title" -> "base64:0KLQtdGB0YI="
                "subscription-name" -> error("Lower priority header read")
                else -> ""
            }
        }
        assertEquals("Тест", group.name)
    }

    @Test fun invalidTitleFallsBackAndMalformedFilenameDoesNotAbort() {
        for (header in listOf("attachment; filename*=UTF-8''%ZZ", "", "attachment; filename*=UTF-8''%20")) {
            val group = ProxyGroup(name = "Subscription #3")
            val subscription = SubscriptionBean()
            SubscriptionResponseMetadata.apply(group, subscription) {
                when (it) {
                    "profile-title" -> "base64:!"
                    "content-disposition" -> header
                    "Subscription-Userinfo" -> "total=100"
                    else -> ""
                }
            }
            assertEquals("Subscription #3", group.name)
            assertEquals("total=100", subscription.subscriptionUserinfo)
        }
        val group = ProxyGroup(name = "Subscription #4")
        SubscriptionResponseMetadata.apply(group, SubscriptionBean()) {
            if (it == "subscription-name") "Fallback" else ""
        }
        assertEquals("Fallback", group.name)
    }

    @Test fun customNamesAndUserScheduleArePreserved() {
        for (name in listOf("Custom group", null, "", "subscription #1")) {
            val subscription = SubscriptionBean().apply { subscriptionUserinfo = "old"; autoUpdate = false; autoUpdateDelay = 90 }
            val group = ProxyGroup(name = name)
            val headers = mutableListOf<String>()
            SubscriptionResponseMetadata.apply(group, subscription) {
                headers.add(it)
                if (it == "profile-update-interval") "24" else ""
            }
            assertEquals(listOf("Subscription-Userinfo", "profile-update-interval"), headers)
            assertEquals("nf-recommended-hours=24", subscription.subscriptionUserinfo)
            assertEquals(name, group.name)
            assertEquals(90, subscription.autoUpdateDelay)
            assertFalse(subscription.autoUpdate)
        }
    }
}
