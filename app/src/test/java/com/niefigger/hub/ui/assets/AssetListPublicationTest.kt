package com.niefigger.hub.ui.assets

import org.junit.Assert.*
import org.junit.Test

class AssetListPublicationTest {
    @Test fun onlyLatestReloadCanPublish() {
        val state = AssetListPublication()
        val first = state.begin()
        assertTrue(state.canPublish(first))
        val second = state.begin()
        assertFalse(state.canPublish(first))
        assertTrue(state.canPublish(second))
    }

    @Test fun closeRejectsPendingAndFutureReloads() {
        val state = AssetListPublication()
        val request = state.begin()
        state.close()
        assertFalse(state.canPublish(request))
        assertFalse(state.canPublish(state.begin()))
    }

    @Test fun independentScreensDoNotSharePublicationLifetime() {
        val first = AssetListPublication()
        val second = AssetListPublication()
        val a = first.begin()
        val b = second.begin()
        first.close()
        assertFalse(first.canPublish(a))
        assertTrue(second.canPublish(b))
    }
}
