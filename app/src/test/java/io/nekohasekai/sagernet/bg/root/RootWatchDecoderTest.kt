package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootWatchDecoderTest {
    private fun snapshot(phase: String, pid: Int = 123, mode: String = "tun") =
        """{"owner":"asteriskbox","supervisorPid":$pid,"mode":"$mode","phase":"$phase"}"""
    private fun initial(phase: String, pid: Int = 123) =
        """{"protocolVersion":2,"requestId":"watch","result":{"code":"ok","snapshot":${snapshot(phase, pid)}}}"""
    private fun event(seq: Long, phase: String, pid: Int = 123) =
        """{"protocolVersion":2,"event":{"sequence":$seq,"type":"$phase","snapshot":${snapshot(phase, pid)}}}"""

    @Test fun pausedAndResidentStoppedAreNotCrashes() {
        val decoder = RootWatchDecoder(123, "tun")
        assertEquals(RootHealth.INACTIVE, decoder.accept(initial("stopped")))
        assertEquals(RootHealth.TRANSITIONING, decoder.accept(event(1, "starting")))
        assertEquals(RootHealth.RUNNING, decoder.accept(event(2, "running")))
        assertEquals(RootHealth.INACTIVE, decoder.accept(event(3, "paused")))
        assertEquals(RootHealth.RUNNING, decoder.accept(event(4, "running")))
    }

    @Test fun rejectsWrongOwnerPidVersionAndSequence() {
        assertNull(RootWatchDecoder(123, "tun").accept(initial("running", 999)))
        assertNull(RootWatchDecoder(123, "tun").accept(initial("running").replace("asteriskbox", "asteriskmeta")))
        assertNull(RootWatchDecoder(123, "tun").accept(initial("running").replace("protocolVersion\":2", "protocolVersion\":1")))
        val decoder = RootWatchDecoder(123, "tun")
        assertNull(decoder.accept(event(1, "running")))
        assertEquals(RootHealth.RUNNING, decoder.accept(initial("running")))
        assertEquals(RootHealth.INACTIVE, decoder.accept(event(4, "paused")))
        assertNull(decoder.accept(event(4, "running")))
        assertNull(decoder.accept(event(5, "running", 999)))
    }

    @Test fun explicitAbsentAndFailedRequireExternalConfirmation() {
        val decoder = RootWatchDecoder(123, "tun")
        assertEquals(RootHealth.ABSENT, decoder.accept("""{"protocolVersion":2,"requestId":"watch","result":{"code":"not_running"}}"""))
        val confirmation = RootHealthConfirmation()
        assertFalse(confirmation.observe(RootHealth.ABSENT))
        assertTrue(confirmation.observe(RootHealth.ABSENT))
    }
}
