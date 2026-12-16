package com.niefigger.hub.config.wireguard.proton

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProtonDiagnosticsTest {
    @Test fun neverCopiesNativeMessages() {
        assertEquals(ProtonDiagnostics.Code.NATIVE_FAILURE, ProtonDiagnostics.nativeCode("private key=secret"))
        assertEquals(ProtonDiagnostics.Code.UNKNOWN, ProtonDiagnostics.classify(IllegalStateException("secret")))
        assertFalse(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.FAILURE, ProtonDiagnostics.Code.UNKNOWN).line().contains("secret"))
    }
    @Test fun probeReportsBothStagesAndSafeFailure() = runBlocking {
        val outer = """{"endpoints":[{"type":"wireguard","tag":"proxy"}],"route":{"final":"proxy"}}"""
        val chain = """{"endpoints":[{"type":"wireguard","tag":"warp-outer"},{"type":"wireguard","tag":"proxy","detour":"warp-outer"}],"route":{"final":"proxy"}}"""
        val entries = mutableListOf<ProtonDiagnostics.Entry>()
        var calls = 0
        try {
            ProtonWarpProbe.verify(ProtonMasqueChain.Prepared(outer, chain), { entries += it }) {
                if (++calls == 1) 40 else throw ProtonDiagnostics.NativeFailure(ProtonDiagnostics.Code.TIMEOUT)
            }
            fail("expected failure")
        } catch (e: ProtonWarpProbe.Failure) {
            assertEquals(ProtonDiagnostics.Code.TIMEOUT, e.code)
        }
        assertEquals(listOf(ProtonDiagnostics.Event.WARP_TEST, ProtonDiagnostics.Event.WARP_OK,
            ProtonDiagnostics.Event.PROTON_TEST, ProtonDiagnostics.Event.PROTON_FAILED), entries.map { it.event })
        assertEquals(40, entries[1].ms)
        assertEquals(ProtonDiagnostics.Code.TIMEOUT, entries.last().code)
    }
}
