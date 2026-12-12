package com.niefigger.hub.bg.proto

import com.niefigger.hub.bg.root.BootInputRevision
import com.niefigger.hub.fmt.ChainStatisticsConfig
import com.niefigger.hub.fmt.SelectorRoutingPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UserSelectionTrafficTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun logicalRouteOnly() {
        val config = """{"experimental":{"clash_api":{"external_controller":"127.0.0.1:9090","secret":"fixture"}}}"""
        val routes = setOf("auto")
        val prepared = ChainStatisticsConfig.prepareRuntimeSession(config, emptyMap(), true, routes)
        assertEquals(routes, prepared.plan.routes)
        assertTrue(prepared.config.contains(""""nf_chain_routes":["auto"]"""))
        assertEquals(config, ChainStatisticsConfig.prepareRuntimeSession(config, emptyMap(), false, routes).config)
    }

    @Test fun repeatedSamplesAndCoreReset() {
        val cursor = RootSelectionTraffic.Cursor()
        val credits = mutableListOf<Pair<Long, Long>>()
        fun sample(rx: Long, tx: Long) = cursor.consume(ChainStatisticsSnapshotPolicy.Bytes(rx, tx)) { a, b ->
            credits.add(a to b)
        }
        sample(10, 20)
        sample(10, 20)
        sample(12, 25)
        sample(1, 2)
        assertEquals(listOf(10L to 20L, 2L to 5L, 1L to 2L), credits)
    }

    @Test fun physicalChangeInvalidatesBootAndActiveSelection() {
        val gate = BootInputRevision(temp.newFolder())
        val token = gate.capture()
        assertTrue(gate.matches(token))
        gate.change {
            assertFalse(gate.matches(token))
            assertTrue(SelectorRoutingPolicy.subscriptionAffected(true, 42L, -1L,
                setOf(3L), emptySet(), setOf(8L), setOf(3L)))
        }
        assertFalse(gate.matches(token))
    }
}
