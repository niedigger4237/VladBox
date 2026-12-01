package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.fmt.ChainStatisticsConfig
import org.junit.Assert.*
import org.junit.Test

class ChainStatisticsRatesTest {
    private val route = ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.ROUTED_PAYLOAD, "route:exit")
    private val wireguard = ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.WIREGUARD_DATAGRAM, "detour:exit")
    private val unavailable = ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.UNAVAILABLE)
    private fun bytes(rx: Long, tx: Long) = ChainStatisticsSnapshotPolicy.Bytes(rx, tx)
    private fun sample(at: Long, rx: Long, tx: Long, session: Long = 1L, profile: Long = 2L) =
        ChainStatisticsSnapshot(session, profile, at, listOf(route), mapOf("route:exit" to bytes(rx, tx)))

    @Test fun firstSampleTotalsAndMeasuredInterval() {
        val rates = ChainStatisticsRates(1, 2)
        val first = rates.update(sample(1000, 3000, 4000))!!.hops.single()
        assertEquals(bytes(3000, 4000), first.total)
        assertNull(first.bytesPerSecond)
        val second = rates.update(sample(2500, 4500, 7000))!!.hops.single()
        assertEquals(bytes(4500, 7000), second.total)
        assertEquals(bytes(1000, 2000), second.bytesPerSecond)
        assertEquals(bytes(0, 0), rates.update(sample(3500, 4500, 7000))!!.hops.single().bytesPerSecond)
    }

    @Test fun missingCountersAreNotZeroAndRecoveryNeedsNewBaseline() {
        val rates = ChainStatisticsRates(1, 2)
        fun multi(at: Long, routeBytes: ChainStatisticsSnapshotPolicy.Bytes?) =
            ChainStatisticsSnapshot(1, 2, at, listOf(wireguard, unavailable, route),
                mapOf("detour:exit" to bytes(at, at)) +
                    (routeBytes?.let { mapOf("route:exit" to it) } ?: emptyMap()))
        rates.update(multi(1000, bytes(10, 20)))
        val missing = rates.update(multi(2000, null))!!.hops
        assertEquals(bytes(1000, 1000), missing[0].bytesPerSecond)
        assertNull(missing[1].total)
        assertNull(missing[2].total)
        assertNull(missing[2].bytesPerSecond)
        val recovered = rates.update(multi(3000, bytes(40, 50)))!!.hops[2]
        assertEquals(bytes(40, 50), recovered.total)
        assertNull(recovered.bytesPerSecond)
        assertEquals(bytes(10, 20), rates.update(multi(4000, bytes(50, 70)))!!.hops[2].bytesPerSecond)
    }

    @Test fun resetsGapsAndPlanChangesDoNotCreateSpikes() {
        val rates = ChainStatisticsRates(1, 2)
        rates.update(sample(1000, 1000, 1000))
        assertNull(rates.update(sample(2000, 50, 2000))!!.hops.single().bytesPerSecond)
        assertEquals(bytes(100, 100), rates.update(sample(3000, 150, 2100))!!.hops.single().bytesPerSecond)
        assertNull(rates.update(sample(9000, 1000000, 1000000))!!.hops.single().bytesPerSecond)
        assertNull(rates.update(sample(9100, 2000000, 2000000))!!.hops.single().bytesPerSecond)
        assertNull(rates.update(null))
        assertNull(rates.update(sample(10100, 3000000, 3000000))!!.hops.single().bytesPerSecond)
        val changed = sample(11100, 4000000, 4000000).copy(sources = listOf(route, unavailable))
        assertNull(rates.update(changed)!!.hops.first().bytesPerSecond)
    }

    @Test fun rejectsWrongSessionProfileAndStaleSamplesWithoutChangingBaseline() {
        val rates = ChainStatisticsRates(1, 2)
        rates.update(sample(1000, 100, 100))
        assertNull(rates.update(sample(1500, 10000, 10000, session = 3)))
        assertNull(rates.update(sample(1600, 10000, 10000, profile = 4)))
        assertNull(rates.update(sample(1000, 10000, 10000)))
        assertNull(rates.update(sample(900, 10000, 10000)))
        assertEquals(bytes(100, 200), rates.update(sample(2000, 200, 300))!!.hops.single().bytesPerSecond)
        rates.update(null)
        assertNull(rates.update(sample(1900, 1, 1)))
        rates.reset()
        assertNull(rates.update(sample(3000, 300, 400))!!.hops.single().bytesPerSecond)
    }

    @Test fun largeCountersDoNotOverflowAndPrecisionIsPreserved() {
        val rates = ChainStatisticsRates(1, 2)
        rates.update(sample(1000, 0, Long.MAX_VALUE - 7))
        val result = rates.update(sample(1250, Long.MAX_VALUE, Long.MAX_VALUE))!!.hops.single()
        assertEquals(bytes(Long.MAX_VALUE, 28), result.bytesPerSecond)
        val precise = ChainStatisticsRates(1, 2)
        precise.update(sample(1000, 0, 0))
        assertEquals(bytes(666, 1333), precise.update(sample(2500, 1000, 2000))!!.hops.single().bytesPerSecond)
    }

    @Test fun peerResetAndDisappearanceDoNotAffectIndependentExitCounter() {
        val peer = ChainStatisticsConfig.Source(ChainStatisticsConfig.Kind.WIREGUARD_PEER, "wg-peer:ingress")
        val rates = ChainStatisticsRates(1, 2)
        fun frame(at: Long, peerBytes: ChainStatisticsSnapshotPolicy.Bytes?, exitBytes: Long) =
            ChainStatisticsSnapshot(1, 2, at, listOf(peer, route),
                mapOf("route:exit" to bytes(exitBytes, exitBytes)) +
                    (peerBytes?.let { mapOf("wg-peer:ingress" to it) } ?: emptyMap()))
        rates.update(frame(1000, bytes(2000, 1000), 500))
        val next = rates.update(frame(2000, bytes(3000, 1500), 900))!!.hops
        assertEquals(bytes(1000, 500), next[0].bytesPerSecond)
        assertEquals(bytes(400, 400), next[1].bytesPerSecond)
        assertEquals(bytes(3000, 1500), next[0].total)
        assertEquals(bytes(900, 900), next[1].total)
        val reset = rates.update(frame(3000, bytes(20, 10), 1200))!!.hops
        assertNull(reset[0].bytesPerSecond)
        assertEquals(bytes(300, 300), reset[1].bytesPerSecond)
        val missing = rates.update(frame(4000, null, 1500))!!.hops
        assertNull(missing[0].total)
        assertEquals(bytes(300, 300), missing[1].bytesPerSecond)
        assertNull(rates.update(frame(5000, bytes(90, 50), 1800))!!.hops[0].bytesPerSecond)
        assertEquals(bytes(10, 10), rates.update(frame(6000, bytes(100, 60), 2100))!!.hops[0].bytesPerSecond)
    }
}
