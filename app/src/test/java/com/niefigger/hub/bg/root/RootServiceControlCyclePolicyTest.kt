package com.niefigger.hub.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootServiceControlCyclePolicyTest {
    private val wg = """{"endpoints":[{"type":"wireguard","tag":"wg"}]}"""
    private val awg = """{"endpoints":[{"type":"wireguard","amnezia":{"jc":4}}]}"""
    private val legacy = """{"outbounds":[{"type":"wireguard"}]}"""
    private val chain = """{"endpoints":[{"type":"wireguard","tag":"wg"}],"outbounds":[{"type":"vless","detour":"wg"}]}"""

    @Test fun retainedCoreWithWireGuardOrAwgMustUseNativeFullCycle() {
        for (config in listOf(wg, awg, legacy, chain))
            assertTrue(RootServiceControlCyclePolicy.requiresFullCycle(true, true, config))
    }

    @Test fun ordinaryPauseAndTunAndDisabledPolicyRemainUnchanged() {
        assertFalse(RootServiceControlCyclePolicy.requiresFullCycle(false, true, wg))
        assertFalse(RootServiceControlCyclePolicy.requiresFullCycle(true, false, wg))
        for (config in listOf("{}", """{"outbounds":[{"type":"vless"}]}""", """{"endpoints":[{"type":"other","tag":"wireguard"}]}"""))
            assertFalse(RootServiceControlCyclePolicy.requiresFullCycle(true, true, config))
    }

    @Test fun fullCycleRequiresActualExactWireGuardType() {
        for (config in listOf(
            "null", "[]", "{",
            """{"endpoints":{"type":"wireguard"}}""",
            """{"outbounds":[null,false,1,"wireguard",{},{"type":true},{"type":null},{"type":["wireguard"]}]}""",
            """{"endpoints":[{"type":"WireGuard"},{"type":"amneziawg"},{"type":"vless","tag":"wireguard"}]}""",
            """{"route":{"type":"wireguard"}}"""
        )) assertFalse(config, RootServiceControlCyclePolicy.requiresFullCycle(true, true, config))
    }

    @Test fun validWireGuardInEitherArraySurvivesUnrelatedMalformedEntries() {
        for (config in listOf(
            """{"endpoints":{},"outbounds":[null,{"type":"wireguard"}]}""",
            """{"endpoints":[false,{"type":"wireguard"}],"outbounds":null}"""
        )) {
            assertTrue(config, RootServiceControlCyclePolicy.requiresFullCycle(true, true, config))
            assertFalse(config, RootServiceControlCyclePolicy.requiresFullCycle(false, true, config))
            assertFalse(config, RootServiceControlCyclePolicy.requiresFullCycle(true, false, config))
        }
    }

    @Test fun retainedCycleAdmissionAndUnderlayRefillStaySeparated() {
        val change = RootUnderlayIdentity.Change(
            RootUnderlayState.Present(101L, "rmnet_data1"),
            RootUnderlayState.Present(202L, "rmnet_data1")
        )
        val vless = """{"outbounds":[{"type":"vless"}]}"""
        val general = RootUnderlayAdmission.Observation(false, true)
        val recovery = RootUnderlayAdmission.Observation(true, true)
        assertTrue(change.requestsRescan)
        assertTrue(general.enabled)
        assertNull(general.sameInterfaceHint(change))
        assertFalse(RootServiceControlCyclePolicy.requiresFullCycle(true, true, vless))
        assertEquals("rmnet_data1", recovery.sameInterfaceHint(change))
        for (config in listOf(wg, awg, legacy, chain))
            assertTrue(RootServiceControlCyclePolicy.requiresFullCycle(true, true, config))
    }

    @Test fun retainedAndFullCyclePausesBothInvalidateDownstreamWork() {
        val vless = """{"outbounds":[{"type":"vless"}]}"""
        for (config in listOf(vless, wg, awg, legacy, chain)) {
            val full = RootServiceControlCyclePolicy.requiresFullCycle(true, true, config)
            assertEquals(config != vless, full)
            val phase = if (full) "stopped" else "paused"
            val health = RootHealth.parse(com.google.gson.JsonParser.parseString(
                """{"code":"ok","snapshot":{"owner":"asteriskbox","supervisorPid":123,"mode":"tun2socks","phase":"$phase"}}"""
            ).asJsonObject, "asteriskbox", 123, "tun2socks")
            assertEquals(RootHealth.INACTIVE, health)
            val gate = RootTetherHealthGate(RootHealth.RUNNING)
            val old = checkNotNull(gate.runningEpoch())
            val terminal = RootHealthConfirmation()
            assertTrue(gate.update(health))
            assertFalse(gate.permits(old))
            repeat(3) { assertFalse(terminal.observe(health.forObserver(true))) }
            assertTrue(gate.update(RootHealth.RUNNING))
            assertFalse(gate.permits(old))
            assertTrue(gate.permits(checkNotNull(gate.runningEpoch())))
        }
    }
}
