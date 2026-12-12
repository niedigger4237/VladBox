package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubscriptionPreparationTest {
    private fun profile(name: String, host: String = "example.org") = VMessBean().apply {
        this.name = name
        serverAddress = host
        uuid = "00000000-0000-4000-8000-000000000001"
        alterId = -1
    }

    private fun settings(resolve: Boolean, dedup: Boolean) = SubscriptionBean().apply {
        initializeDefaultValues()
        forceResolve = resolve
        deduplication = dedup
    }

    @Test fun emptyInputFailsBeforeResolver() = runBlocking {
        val failure = runCatching {
            SubscriptionPreparation.prepare(emptyList(), ProxyGroup(id = 7), settings(true, true)) { _, _ ->
                error("Empty input must not reach resolver")
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("Subscription contains no valid profiles", failure?.message)
    }

    @Test fun disabledResolveStillInitializesDefaultsAndPreservesOrder() = runBlocking {
        val a = profile("A")
        val b = profile("B")
        val prepared = SubscriptionPreparation.prepare(listOf(a, b), ProxyGroup(id = 7),
            settings(false, false)) { _, _ -> error("Resolver disabled") }
        assertEquals(listOf("A", "B"), prepared.beans.map { it.name })
        assertTrue(prepared.duplicates.isEmpty())
        assertSame(a, prepared.beans[0])
        assertSame(b, prepared.beans[1])
        assertEquals(1080, a.serverPort.toInt())
        assertEquals("", a.customOutboundJson)
    }

    @Test fun resolverRunsAfterDefaultsAndBeforeDeduplication() = runBlocking {
        val a = profile("A")
        val b = profile("B", "other.example.org")
        val input = listOf(a, b)
        val subscription = settings(true, false)
        var calls = 0
        val prepared = SubscriptionPreparation.prepare(input, ProxyGroup(id = 7), subscription) { profiles, groupId ->
            calls++
            assertEquals(7L, groupId)
            assertSame(input, profiles)
            assertEquals(1080, profiles[0].serverPort.toInt())
            assertEquals("", profiles[1].customOutboundJson)
            profiles.forEach { it.serverAddress = "192.0.2.1" }
            subscription.deduplication = true
        }
        assertEquals(1, calls)
        assertEquals(listOf("B"), prepared.duplicates)
        assertSame(a, prepared.beans.single())
        assertEquals("192.0.2.1", a.serverAddress)
    }

    @Test fun cancellationEscapesBeforeNameDeduplication() = runBlocking {
        val a = profile("Same")
        val b = profile("Same", "other.example.org")
        val cancellation = CancellationException("fixture")
        val failure = runCatching {
            SubscriptionPreparation.prepare(listOf(a, b), ProxyGroup(id = 7), settings(true, false)) { _, _ ->
                throw cancellation
            }
        }.exceptionOrNull()
        assertSame(cancellation, failure)
        assertEquals("Same", a.name)
        assertEquals("Same", b.name)
    }

    @Test fun mixedResolveOnlyRewritesTheStandaloneProfile() = runBlocking {
        val fixture = com.niefigger.hub.subscription.parse.XrayAutoSelectDefinitionTest().fixture()
        val auto = com.niefigger.hub.subscription.parse.XrayAutoSelectDefinition.prepare(fixture).single()
        val original = auto.definition
        val regular = profile("standalone")
        val prepared = SubscriptionPreparation.prepare(listOf(auto, regular), ProxyGroup(id = 7),
            settings(true, false)) { profiles, _ ->
            assertSame(regular, profiles.single())
            profiles.single().serverAddress = "192.0.2.1"
        }
        assertSame(auto, prepared.beans.first())
        assertEquals(original, auto.definition)
        assertEquals("192.0.2.1", prepared.beans.last().serverAddress)
    }

    @Test fun forceResolvePreservesLocalServices() = runBlocking {
        val local = profile("local", "localhost.")
        val remote = profile("other")
        val prepared = SubscriptionPreparation.prepare(listOf(local, remote), ProxyGroup(), settings(true, false)) { beans, _ ->
            assertEquals(1, beans.size)
            assertSame(remote, beans.single())
            remote.serverAddress = "192.0.2.1"
        }
        assertEquals(listOf("localhost.", "192.0.2.1"), prepared.beans.map { it.serverAddress })
    }
}
