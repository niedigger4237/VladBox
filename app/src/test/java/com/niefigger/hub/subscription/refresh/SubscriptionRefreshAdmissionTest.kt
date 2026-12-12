package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRefreshAdmissionTest {
    private val link = "https://example.org/subscription"

    private fun settings() = SubscriptionBean().apply {
        initializeDefaultValues()
        this.link = this@SubscriptionRefreshAdmissionTest.link
        autoUpdate = true
    }

    private fun group(settings: SubscriptionBean?) =
        ProxyGroup(id = 7, type = GroupType.SUBSCRIPTION, subscription = settings)

    private fun admit(current: ProxyGroup?, original: SubscriptionBean = settings(),
                      byUser: Boolean = false, connected: () -> Boolean = { true }) =
        SubscriptionRefreshAdmission.requireCurrent(current, original, link, byUser, connected)

    @Test fun missingOrRepurposedGroupsAreRejected() {
        assertEquals("Subscription group no longer exists",
            runCatching { admit(null) }.exceptionOrNull()?.message)
        assertEquals("Group is no longer a subscription",
            runCatching { admit(ProxyGroup(id = 7, type = GroupType.BASIC)) }.exceptionOrNull()?.message)
        assertEquals("Group is no longer a subscription",
            runCatching { admit(group(null)) }.exceptionOrNull()?.message)
    }

    @Test fun changedRefreshSettingsRejectBeforeConnectionRead() {
        val edits: List<(SubscriptionBean) -> Unit> = listOf(
            { it.link = "https://example.net/changed" },
            { it.forceResolve = true },
            { it.deduplication = true },
            { it.customUserAgent = "changed" },
            { it.requestHeaders = "Accept: application/json" },
            { it.responseFormat = SubscriptionBean.FORMAT_XRAY_JSON },
            { it.sendDeviceId = true },
            { it.sendDeviceInfo = true },
            { it.updateWhenConnectedOnly = true }
        )
        for (edit in edits) {
            val current = settings().also(edit)
            val failure = runCatching {
                admit(group(current)) { error("Stale settings must not read connection") }
            }.exceptionOrNull()
            assertEquals("Subscription settings changed during update; refresh again", failure?.message)
        }
    }

    @Test fun manualRefreshDoesNotReapplyAutomaticConnectionGate() {
        val original = settings().apply { updateWhenConnectedOnly = true }
        val current = settings().apply {
            updateWhenConnectedOnly = true
            autoUpdate = false
        }
        val group = group(current)
        val admitted = admit(group, original, byUser = true) { error("Manual refresh must not read connection") }
        assertSame(group, admitted.first)
        assertSame(current, admitted.second)
    }

    @Test fun automaticRefreshReadsConnectionOnlyWhenRequired() {
        val original = settings()
        val disabled = group(settings().apply { autoUpdate = false })
        assertEquals("Subscription settings changed during update; refresh again",
            runCatching { admit(disabled, original) { error("Disabled auto update must not read connection") } }
                .exceptionOrNull()?.message)
        val unrestricted = group(settings())
        assertSame(unrestricted, admit(unrestricted, original) { error("Unrestricted refresh must not read connection") }.first)
        original.updateWhenConnectedOnly = true
        val connectedOnly = group(settings().apply { updateWhenConnectedOnly = true })
        var reads = 0
        assertEquals("Subscription settings changed during update; refresh again",
            runCatching { admit(connectedOnly, original) { reads++; false } }.exceptionOrNull()?.message)
        assertSame(connectedOnly, admit(connectedOnly, original) { reads++; true }.first)
        assertEquals(2, reads)
    }

    @Test fun unrelatedCurrentEditsAreRetainedWithoutCopying() {
        val current = settings().apply { autoUpdateDelay = 30; lastUpdated = 123; subscriptionUserinfo = "old" }
        val group = group(current).apply { name = "User renamed"; isSelector = true }
        val admitted = admit(group)
        assertSame(group, admitted.first)
        assertSame(current, admitted.second)
        assertEquals("User renamed", admitted.first.name)
        assertEquals(30, admitted.second.autoUpdateDelay.toInt())
        assertEquals(123, admitted.second.lastUpdated.toInt())
        assertEquals("old", admitted.second.subscriptionUserinfo)
    }
}
