package com.niefigger.hub.config.wireguard.proton

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ProtonAwgNetworkCacheTest {
    private val candidate = ProtonAwgSelection.pooledCandidates(listOf("example.com"), random = Random(1)).first()
    @Test fun differentNetworksAndUnknownScopeNeverShareHint() {
        val cache = ProtonAwgNetworkCache<String>({ 100L })
        cache.remember("wifi", candidate)
        assertEquals(candidate, cache.get("wifi"))
        assertNull(cache.get("cellular"))
        assertNull(cache.get(null))
        cache.remember(null, candidate)
        assertNull(cache.get(null))
        cache.forget("cellular")
        assertEquals(candidate, cache.get("wifi"))
        cache.forget("wifi")
        assertNull(cache.get("wifi"))
    }

    @Test fun expiresByMonotonicTimeAndRejectsClockRollback() {
        var now = 100L
        val cache = ProtonAwgNetworkCache<String>({ now }, ttlMs = 30)
        cache.remember("wifi", candidate)
        now = 129
        assertEquals(candidate, cache.get("wifi"))
        now = 130
        assertNull(cache.get("wifi"))
        cache.remember("wifi", candidate)
        now = 129
        assertNull(cache.get("wifi"))
    }

    @Test fun boundedLruAndExplicitClear() {
        val cache = ProtonAwgNetworkCache<String>({ 100L }, capacity = 2)
        cache.remember("a", candidate)
        cache.remember("b", candidate)
        assertEquals(candidate, cache.get("a"))
        cache.remember("c", candidate)
        assertNull(cache.get("b"))
        assertEquals(candidate, cache.get("a"))
        cache.clear()
        assertNull(cache.get("a"))
        assertNull(cache.get("c"))
    }

    @Test fun rejectsUnadmittedOrIncompleteNativeTuple() {
        val cache = ProtonAwgNetworkCache<String>({ 100L })
        cache.remember("a", candidate.copy(endpoint = "192.0.2.1:2408"))
        assertNull(cache.get("a"))
        cache.remember("a", ProtonAwgSelection.nativeCandidates.first())
        assertNull(cache.get("a"))
        cache.remember("a", ProtonAwgSelection.DEFAULT)
        assertEquals(ProtonAwgSelection.DEFAULT, cache.get("a"))
    }
}
