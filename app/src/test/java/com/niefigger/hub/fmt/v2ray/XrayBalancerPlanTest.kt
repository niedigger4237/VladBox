package com.niefigger.hub.fmt.v2ray

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayBalancerPlanTest {
    private fun plan(routing: String, monitor: String = "") = XrayBalancerPlan.parse(JSONObject(
        """{"outbounds":[{"tag":"nl-1"},{"tag":"lte-1"},{"tag":"nl-2"},{"tag":"NL-3"},{"tag":"direct"}],
           "routing":$routing $monitor}"""))

    @Test fun prefixMembershipPreservesOrderAndSeparatesGroups() {
        val result = plan("""{"balancers":[
            {"tag":"nl","selector":["nl-","nl-1"],"strategy":{"type":"leastPing"}},
            {"tag":"lte","selector":["lte-"],"strategy":{"type":"leastPing"},"fallbackTag":"direct"}],
            "rules":[{"balancerTag":"lte"},{"balancerTag":"nl"},{"balancerTag":"nl"}]}""",
            ""","observatory":{"subjectSelector":["nl-","lte-"]}""")
        assertEquals(XrayBalancerPlan.MonitorKind.OBSERVATORY, result.monitorKind)
        assertEquals(listOf(0, 1, 2), result.observedIndices)
        assertEquals(listOf(0, 2), result.groups[0].memberIndices)
        assertEquals(listOf(1, 2), result.groups[0].ruleIndices)
        assertEquals(listOf(1), result.groups[1].memberIndices)
        assertEquals(4, result.groups[1].fallbackIndex)
        assertTrue(result.groups.all { it.monitorCoverageComplete })
    }

    @Test fun burstAndPartialCoverageAreNotTreatedAsComplete() {
        val result = plan("""{"balancers":[{"tag":"auto","selector":["nl-"],"strategy":{"type":"leastPing"}}]}""",
            ""","burstObservatory":{"subjectSelector":["nl-1"],"pingConfig":{"sampling":10}}""")
        assertEquals(XrayBalancerPlan.MonitorKind.BURST, result.monitorKind)
        assertFalse(result.groups.single().monitorCoverageComplete)
        assertTrue(result.groups.single().ruleIndices.isEmpty())
    }

    @Test fun defaultStrategyIsNotLeastPing() {
        val result = plan("""{"balancers":[{"tag":"auto","selector":["nl-"]}]}""")
        assertEquals("random", result.groups.single().strategy)
        assertEquals(XrayBalancerPlan.MonitorKind.NONE, result.monitorKind)
    }

    @Test fun missingMembersFallbackAndRouteTargetsAreRejected() {
        for (routing in listOf(
            """{"balancers":[{"tag":"a","selector":["unknown"]}]}""",
            """{"balancers":[{"tag":"a","selector":["nl-"],"fallbackTag":"unknown"}]}""",
            """{"balancers":[{"tag":"a","selector":["nl-"]}],"rules":[{"balancerTag":"missing"}]}""",
            """{"balancers":[{"tag":"a","selector":["nl-"]},{"tag":"a","selector":["lte-"]}]}""",
            """{"balancers":[{"tag":"a","selector":[""]}]}""",
            """{"balancers":[{"tag":"a","selector":[1]}]}""",
            """{"balancers":[{"tag":"a","selector":["nl-"],"strategy":{"type":"unknown"}}]}""",
            """{"balancers":[{"tag":"a","selector":["nl-"]}],"rules":[{"balancerTag":"a","outboundTag":"direct"}]}"""
        )) assertTrue(runCatching { plan(routing) }.isFailure)
    }

    @Test fun duplicateOutboundTagsAndAmbiguousMonitorRejected() {
        val config = JSONObject("""{"outbounds":[{"tag":"n"},{"tag":"n"}],
            "routing":{"balancers":[{"tag":"a","selector":["n"]}]}}""")
        assertTrue(runCatching { XrayBalancerPlan.parse(config) }.isFailure)
        assertTrue(runCatching {
            plan("""{"balancers":[{"tag":"a","selector":["nl-"]}]}""",
                ""","observatory":{"subjectSelector":["nl-"]},"burstObservatory":{"subjectSelector":["nl-"]}""")
        }.isFailure)
    }

    @Test fun separateConfigsNeverShareMembership() {
        val first = plan("""{"balancers":[{"tag":"a","selector":["nl-"]}]}""")
        val second = XrayBalancerPlan.parse(JSONObject("""{"outbounds":[{"tag":"nl-other"}],
            "routing":{"balancers":[{"tag":"a","selector":["nl-"]}]}}"""))
        assertEquals(listOf(0, 2), first.groups.single().memberIndices)
        assertEquals(listOf(0), second.groups.single().memberIndices)
    }
}
