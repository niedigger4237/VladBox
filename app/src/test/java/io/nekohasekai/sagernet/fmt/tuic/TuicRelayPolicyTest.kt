package io.nekohasekai.sagernet.fmt.tuic

import org.junit.Assert.*
import org.junit.Test

class TuicRelayPolicyTest {
    @Test fun nativeAndQuicRemainUnchanged() {
        assertEquals(mapOf("udp_relay_mode" to "native"), tuicRelayOptions("native", false))
        assertEquals(mapOf("udp_relay_mode" to "quic"), tuicRelayOptions("quic", false))
        assertTrue(tuicRelayOptions(null, false).isEmpty())
    }
    @Test fun udpOverStreamOmitsExplicitRelayMode() {
        assertEquals(mapOf("udp_over_stream" to true), tuicRelayOptions("native", true))
        assertEquals(mapOf("udp_over_stream" to true), tuicRelayOptions(null, true))
    }
    @Test fun quicAndUdpOverStreamRemainIncompatible() {
        assertTrue(runCatching { tuicRelayOptions("quic", true) }.isFailure)
    }
}
