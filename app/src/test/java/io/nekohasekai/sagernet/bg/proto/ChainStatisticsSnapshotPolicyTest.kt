package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.fmt.ChainStatisticsConfig
import io.nekohasekai.sagernet.fmt.ChainTrafficHop
import io.nekohasekai.sagernet.fmt.ChainTrafficLink
import io.nekohasekai.sagernet.fmt.ChainTrafficMapping
import org.junit.Assert.*
import org.junit.Test

class ChainStatisticsSnapshotPolicyTest {
    @Test fun planPreservesPhysicalOrderAndUnavailableHops() {
        val chain = ChainTrafficMapping(10, "exit", listOf(
            ChainTrafficHop(1, 1, "first", "name", "vless", false, false, null),
            ChainTrafficHop(2, 2, "middle", "name", "wg", false, false, ChainTrafficLink("first")),
            ChainTrafficHop(3, 3, "exit", "name", "vless", false, false, ChainTrafficLink("middle"))
        ))
        val plan = ChainStatisticsConfig.Plan(setOf("exit"), emptyMap(), mapOf("middle" to "first"))
        val result = ChainStatisticsSnapshotPolicy.decodePlan(ChainStatisticsSnapshotPolicy.encodePlan(chain, plan))!!
        assertEquals(listOf("detour:middle", null, "route:exit"), result.map { it.key })
        assertEquals(ChainStatisticsConfig.Kind.UNAVAILABLE, result[1].kind)
        val labels = ChainStatisticsSnapshotPolicy.decodeLabels(
            ChainStatisticsSnapshotPolicy.encodePlan(chain, plan), 3)!!
        assertEquals(listOf("vless", "wg", "vless"), labels.map { it.protocol })
        assertEquals(listOf("name", "name", "name"), labels.map { it.name })
        assertNull(ChainStatisticsSnapshotPolicy.decodeLabels("[]", 3))
        assertNull(ChainStatisticsSnapshotPolicy.decodePlan(""))
        assertNull(ChainStatisticsSnapshotPolicy.decodePlan("""[{"kind":"ROUTED_PAYLOAD","key":"detour:wrong"}]"""))
        assertNull(ChainStatisticsSnapshotPolicy.decodePlan("""[{"kind":"ROUTED_PAYLOAD","key":"route:x"},{"kind":"ROUTED_PAYLOAD","key":"route:x"}]"""))
    }

    @Test fun planCacheReusesOnlyValidImmutablePlan() = kotlinx.coroutines.runBlocking {
        val cache = ChainStatisticsPlanCache()
        var calls = 0
        assertNull(cache.resolve { calls++; "" })
        val first = cache.resolve {
            calls++
            """[{"kind":"ROUTED_PAYLOAD","key":"route:exit","name":"Exit","protocol":"WG"}]"""
        }!!
        assertSame(first, cache.resolve { calls++; error("cached plan should not be fetched") })
        assertEquals(2, calls)
        assertEquals(setOf("route:exit"), first.keys)
        assertEquals("Exit", first.labels.single().name)
        val fresh = ChainStatisticsPlanCache()
        assertNull(fresh.resolve { "" })
    }

    @Test fun onlyExpectedValidCountersAreReturnedAndMissingIsNotZero() {
        val result = ChainStatisticsSnapshotPolicy.decodeCounters(
            """{"version":1,"counters":{"route:exit":{"rx":0,"tx":9223372036854775807},"detour:bad":{"rx":-1,"tx":5},"detour:string":{"rx":"1","tx":5},"detour:fraction":{"rx":1.5,"tx":5},"detour:overflow":{"rx":9223372036854775808,"tx":5},"route:other":{"rx":1,"tx":2}}}""",
            setOf("route:exit","detour:bad","detour:string","detour:fraction","detour:overflow","route:missing")
        )
        assertEquals(mapOf("route:exit" to ChainStatisticsSnapshotPolicy.Bytes(0, Long.MAX_VALUE)), result)
        assertNull(ChainStatisticsSnapshotPolicy.decodeCounters("""{"version":2,"counters":{}}""", emptySet()))
        assertNull(ChainStatisticsSnapshotPolicy.decodeCounters("""{"version":1}""", emptySet()))
        assertEquals(emptyMap<String, ChainStatisticsSnapshotPolicy.Bytes>(),
            ChainStatisticsSnapshotPolicy.decodeCounters("""{"version":1,"counters":{}}""", setOf("route:missing")))
    }
}
