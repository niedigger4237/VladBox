package com.niefigger.hub.util.logging

import org.junit.Assert.*
import org.junit.Test

class GeneratorLogPolicyTest {
    @Test fun onlyStructuredDetourTimingsAreSummarized() {
        val event = "HD3 stage=SESSION_CONFIRMED stage_ms=13 total_ms=201"
        val line = "INFO endpoint/wireguard[proxy]: $event"
        assertTrue(GeneratorLogPolicy.matches(line, GeneratorLogPolicy.Filter.HANDSHAKE))
        assertEquals(event, GeneratorLogPolicy.handshakeStage(line))
        assertEquals(null, GeneratorLogPolicy.handshakeStage("$line token=secret"))
        assertEquals(null, GeneratorLogPolicy.handshakeStage("HD3 stage=SECRET stage_ms=42"))
    }

    @Test fun socketFailureDoesNotImpersonateATimedStage() {
        val event = "HD3 socket=BIND result=IO errno=13"
        val filter = GeneratorLogPolicy.Filter.HANDSHAKE
        assertTrue(GeneratorLogPolicy.matches("INFO $event", filter))
        assertTrue(GeneratorLogPolicy.handshakeFailure(event))
        assertFalse(GeneratorLogPolicy.handshakeFailure("HD3 socket=READY result=OK errno=0"))
        assertNull(GeneratorLogPolicy.handshakeStage(event))
        assertFalse(GeneratorLogPolicy.matches(event, GeneratorLogPolicy.Filter.OTHER))
        assertFalse(GeneratorLogPolicy.matches("$event secret", filter))
        assertFalse(GeneratorLogPolicy.matches(event.replace("IO", "PRIVATE"), filter))
    }

    @Test fun explicitSourcesAndSeverity() {
        val warp = GeneratorLogPolicy.format(GeneratorLogPolicy.Source.WARP, "FAILED", "123 FAILED code=DNS")
        val proton = GeneratorLogPolicy.format(GeneratorLogPolicy.Source.PROTON, "PARTIAL_SUCCESS", "124 PARTIAL_SUCCESS")
        assertEquals("[Error] [WARP] 123 FAILED code=DNS", warp)
        assertTrue(GeneratorLogPolicy.matches("12:00:00 " + warp, GeneratorLogPolicy.Filter.WARP))
        assertFalse(GeneratorLogPolicy.matches(warp, GeneratorLogPolicy.Filter.PROTON))
        assertEquals("[Warning] [Proton] 124 PARTIAL_SUCCESS", proton)
        assertTrue(GeneratorLogPolicy.matches(proton, GeneratorLogPolicy.Filter.PROTON))
        assertTrue(GeneratorLogPolicy.matches("INFO[0000] outbound: WARP connection", GeneratorLogPolicy.Filter.OTHER))
        assertTrue(GeneratorLogPolicy.matches(warp, GeneratorLogPolicy.Filter.ALL))
    }
    @Test fun rejectsMultilinePayloads() {
        assertTrue(runCatching {
            GeneratorLogPolicy.format(GeneratorLogPolicy.Source.WARP, "BEGIN", "BEGIN\nextra")
        }.isFailure)
    }
}
