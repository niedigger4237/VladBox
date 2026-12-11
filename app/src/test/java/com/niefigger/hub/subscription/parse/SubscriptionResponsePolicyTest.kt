package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionResponsePolicyTest {
    private fun vless(host: String, port: Int) = VMessBean().apply {
        alterId = -1
        serverAddress = host
        serverPort = port
    }

    @Test fun onlyExactObservedSentinelsAreRejected() {
        val sentinel = vless("0.0.0.0", 1)
        assertTrue(SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(listOf(sentinel)))
        assertTrue(SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(listOf(sentinel, sentinel)))
        assertFalse(SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(emptyList()))
        assertFalse(SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(listOf(sentinel, vless("example.org", 443))))
        assertFalse(SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(listOf(vless("127.0.0.1", 1))))
        assertFalse(SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(listOf(vless("0.0.0.0", 443))))
        assertFalse(SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(listOf(sentinel.apply { alterId = 0 })))
    }
}
