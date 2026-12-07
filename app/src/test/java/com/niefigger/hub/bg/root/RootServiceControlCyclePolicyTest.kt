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
}
