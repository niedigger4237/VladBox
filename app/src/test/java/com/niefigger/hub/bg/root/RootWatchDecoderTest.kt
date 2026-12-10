package com.niefigger.hub.bg.root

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

    @Test fun invalidEventDoesNotConsumeSequence() {
        val decoder = RootWatchDecoder(123, "tun")
        assertEquals(RootHealth.RUNNING, decoder.accept(initial("running")))
        assertNull(decoder.accept(event(8, "paused", 999)))
        assertEquals(RootHealth.INACTIVE, decoder.accept(event(1, "paused")))
    }

    @Test fun retryBacksOffOnShortStreamsAndResetsAfterStableLease() {
        var retry = RootWatchRetryPolicy.MIN_RETRY_MS
        repeat(10) { retry = RootWatchRetryPolicy.retryAfter(retry, true, 50L) }
        assertEquals(60_000L, retry)
        assertEquals(2_000L, RootWatchRetryPolicy.retryAfter(retry, true, 300_000L))
        assertEquals(60_000L, RootWatchRetryPolicy.retryAfter(retry, false, 300_000L))
        assertEquals(2_000L, RootWatchRetryPolicy.statusInterval(RootHealth.FAILED))
        assertEquals(5_000L, RootWatchRetryPolicy.statusInterval(RootHealth.RUNNING))
    }

    @Test fun explicitAbsentAndFailedRequireExternalConfirmation() {
        val decoder = RootWatchDecoder(123, "tun")
        assertEquals(RootHealth.ABSENT, decoder.accept("""{"protocolVersion":2,"requestId":"watch","result":{"code":"not_running"}}"""))
        val confirmation = RootHealthConfirmation()
        assertFalse(confirmation.observe(RootHealth.ABSENT))
        assertTrue(confirmation.observe(RootHealth.ABSENT))
    }

    @Test fun failedCycleCanResumeOnSameSupervisor() {
        val decoder = RootWatchDecoder(123, "tun")
        assertEquals(RootHealth.RUNNING, decoder.accept(initial("running")))
        val stopped = event(1, "stopped").replace(
            "\"phase\":\"stopped\"", "\"phase\":\"stopped\",\"error\":{\"code\":\"child-exited\",\"component\":\"core\",\"message\":\"required core exited\"}")
        assertEquals(RootHealth.CYCLE_FAILED, decoder.accept(stopped))
        assertEquals(RootHealth.TRANSITIONING, decoder.accept(event(2, "starting")))
        assertEquals(RootHealth.RUNNING, decoder.accept(event(3, "running")))
    }

    @Test fun watchAdmissionDependsOnVerifiedPidNotServiceControl() {
        assertTrue(RootWatchRetryPolicy.canWatch(123))
        assertFalse(RootWatchRetryPolicy.canWatch(0))
        assertFalse(RootWatchRetryPolicy.canWatch(-1))
    }

    @Test fun fallbackWithoutServiceControlKeepsStableStatusCadence() {
        assertEquals(10_000L, RootWatchRetryPolicy.retryAfter(2_000L, false, 50L, false))
        assertEquals(20_000L, RootWatchRetryPolicy.retryAfter(10_000L, true, 50L, false))
        assertEquals(60_000L, RootWatchRetryPolicy.retryAfter(60_000L, false, 50L, false))
        assertEquals(2_000L, RootWatchRetryPolicy.retryAfter(60_000L, true, 300_000L, false))
        for (health in listOf(RootHealth.RUNNING, RootHealth.UNKNOWN, RootHealth.INACTIVE)) {
            assertEquals(10_000L, RootWatchRetryPolicy.statusInterval(health, false))
            assertEquals(5_000L, RootWatchRetryPolicy.statusInterval(health, true))
        }
        for (health in listOf(RootHealth.ABSENT, RootHealth.FAILED, RootHealth.TRANSITIONING)) {
            assertEquals(2_000L, RootWatchRetryPolicy.statusInterval(health, false))
            assertEquals(2_000L, RootWatchRetryPolicy.statusInterval(health, true))
        }
    }

    @Test fun staleOrForeignWatchFramesCannotResumePausedDownstreamEpoch() {
        val decoder = RootWatchDecoder(123, "tun")
        val gate = RootTetherHealthGate(checkNotNull(decoder.accept(initial("running"))))
        val original = checkNotNull(gate.runningEpoch())
        assertTrue(gate.update(checkNotNull(decoder.accept(event(10, "paused")))))
        assertFalse(gate.permits(original))
        for (frame in listOf(
            event(9, "running"),
            event(10, "running"),
            event(90, "running", 124),
            event(91, "running").replace("\"mode\":\"tun\"", "\"mode\":\"tproxy\""),
            event(92, "running").replace("asteriskbox", "other")
        )) {
            val health = decoder.accept(frame)
            assertNull(health)
            assertNull(gate.runningEpoch())
        }
        assertTrue(gate.update(checkNotNull(decoder.accept(event(11, "running")))))
        val resumed = checkNotNull(gate.runningEpoch())
        assertFalse(gate.permits(original))
        assertTrue(gate.permits(resumed))
        assertNull(decoder.accept(event(10, "paused")))
        assertTrue(gate.permits(resumed))
    }

    @Test fun replacementWatchStartsIndependentSequenceAndRejectsOldSupervisor() {
        val old = RootWatchDecoder(123, "tun")
        assertEquals(RootHealth.RUNNING, old.accept(initial("running")))
        assertEquals(RootHealth.INACTIVE, old.accept(event(100, "paused")))
        val replacement = RootWatchDecoder(124, "tun")
        assertNull(replacement.accept(initial("running")))
        assertEquals(RootHealth.INACTIVE, replacement.accept(initial("paused", 124)))
        assertNull(replacement.accept(event(101, "running")))
        assertEquals(RootHealth.RUNNING, replacement.accept(event(1, "running", 124)))
        assertNull(replacement.accept(event(102, "paused")))
        assertEquals(RootHealth.INACTIVE, replacement.accept(event(2, "paused", 124)))
    }
}
