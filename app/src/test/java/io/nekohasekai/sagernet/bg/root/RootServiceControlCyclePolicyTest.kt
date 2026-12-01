package io.nekohasekai.sagernet.bg.root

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
}
