package com.niefigger.hub.subscription.http

import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubscriptionTopologyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun localLiteralsOnly() {
        for (address in listOf("LOCALHOST.", "127.255.255.255", "0:0:0::1", "[::0001]", "::ffff:127.0.0.2"))
            assertTrue(address, SubscriptionPayloadShape.isLoopback(address))
        for (address in listOf("localhost.invalid", "127.0.0.1.invalid", "127.0.0.256", "::", "fd00::1",
            "192.168.0.2", "::ffff:192.0.2.1", "example.org:443", "::1.invalid"))
            assertFalse(address, SubscriptionPayloadShape.isLoopback(address))
    }

    @Test fun flatLinksRemainIndependent() = runBlocking {
        val hosts = listOf("127.0.0.1", "[::1]", "localhost", "proxy.example.org")
        val links = hosts.mapIndexed { index, host ->
            "vless://00000000-0000-4000-8000-000000000001@$host:${443 + index}?encryption=none#Super_Balancer"
        }.joinToString("\n")
        val profiles = requireNotNull(SubscriptionFormatParser.parseRaw(links, allowAutoSelectDefinitions = true))
        assertEquals(4, profiles.size)
        assertEquals(SubscriptionTopology(3, 3, 1, 0), SubscriptionTopology.count(profiles))
        val group = AutoSelectBean().apply { serverAddress = "127.0.0.1" }
        assertEquals("Subscription topology: loopbackProfiles=3 vlessLoopbackProfiles=3 ordinaryProfiles=1 autoSelectGroups=1",
            SubscriptionDiagnostics.topology(profiles + group))
    }

    @Test fun summarySurvivesSessionLogResetUntilExplicitClear() {
        val snapshot = SubscriptionSnapshot(folder.root)
        assertNull(snapshot.read())
        snapshot.save(SubscriptionTopology(1, 0, 0, 0))
        val counts = SubscriptionTopology(3, 2, 24, 1)
        snapshot.save(counts)
        val file = folder.root.listFiles()!!.single()
        assertEquals(16L, file.length())
        folder.newFile("niefigger.log").writeText("")
        assertEquals(counts, SubscriptionSnapshot(folder.root).read())
        file.appendText("invalid")
        assertNull(snapshot.read())
        snapshot.save(counts)
        snapshot.clear()
        assertNull(snapshot.read())
    }
}
