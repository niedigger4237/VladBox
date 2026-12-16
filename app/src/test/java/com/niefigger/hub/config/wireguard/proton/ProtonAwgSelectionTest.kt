package com.niefigger.hub.config.wireguard.proton

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProtonAwgSelectionTest {
    @Test fun firstFullyVerifiedCandidateWins() = runBlocking {
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val selected = ProtonAwgSelection.select(
            prepare = { candidate ->
                attempts += candidate
                ProtonMasqueChain.Prepared("outer", "chain-${attempts.size}")
            },
            verify = {
                when (attempts.size) {
                    1 -> throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.WARP)
                    2 -> throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.PROTON)
                    else -> ProtonMasqueChain.ProbeResult(40, 80)
                }
            }
        )
        assertEquals(3, selected.attempts)
        assertEquals(attempts.last(), selected.candidate)
        assertEquals("chain-3", selected.prepared.chainJson)
        assertEquals(80, selected.latency.endToEndMs)
    }

    @Test fun allFailuresAreBoundedAndClassified() = runBlocking {
        val choices = ProtonAwgSelection.candidates
        var attempts = 0
        try {
            ProtonAwgSelection.select(prepare = { attempts++; ProtonMasqueChain.Prepared("outer", "chain") },
                verify = { throw ProtonWarpProbe.Failure(if (attempts % 2 == 0) ProtonWarpProbe.Stage.PROTON else ProtonWarpProbe.Stage.WARP) })
            fail("Expected exhaustion")
        } catch (e: ProtonAwgSelection.Exhausted) {
            assertEquals(choices.size, e.attempted)
            assertEquals(3, e.warpFailures)
            assertEquals(3, e.protonFailures)
        }
        assertEquals(choices.size, attempts)
    }

    @Test fun cancellationStopsWithoutTryingOtherCandidates() = runBlocking {
        var attempts = 0
        try {
            ProtonAwgSelection.select(
                prepare = { attempts++; ProtonMasqueChain.Prepared("outer", "chain") },
                verify = { throw CancellationException("cancel") })
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
        assertEquals(1, attempts)
    }

    @Test fun preparationErrorsDoNotCauseMoreRegistrations() = runBlocking {
        var attempts = 0
        try {
            ProtonAwgSelection.select(prepare = { attempts++; error("registration failed") },
                verify = { error("must not probe") })
            fail("Expected preparation failure")
        } catch (e: IllegalStateException) {
            assertEquals("registration failed", e.message)
        }
        assertEquals(1, attempts)
    }

    @Test fun rankUsesEndToEndLatencyThenOuterLatency() = runBlocking {
        val choices = ProtonAwgSelection.candidates.take(4)
        var attempt = 0
        val selected = ProtonAwgSelection.select(choices,
            mode = ProtonAwgSelection.Mode.LOWEST_LATENCY,
            prepare = { ProtonMasqueChain.Prepared("outer", "chain-${++attempt}") },
            verify = {
                when (attempt) {
                    1 -> ProtonMasqueChain.ProbeResult(10, 90)
                    2 -> ProtonMasqueChain.ProbeResult(30, 70)
                    3 -> ProtonMasqueChain.ProbeResult(20, 70)
                    else -> throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.PROTON)
                }
            })
        assertEquals(choices[2], selected.candidate)
        assertEquals("chain-3", selected.prepared.chainJson)
        assertEquals(4, selected.attempts)
        assertEquals(3, selected.successful)
        assertFalse(selected.reused)
    }

    @Test fun preferredIsRecheckedBeforeReuse() = runBlocking {
        val choices = ProtonAwgSelection.candidates.take(3)
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val selected = ProtonAwgSelection.select(choices,
            mode = ProtonAwgSelection.Mode.LOWEST_LATENCY, preferred = choices.last(),
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "fresh") },
            verify = { ProtonMasqueChain.ProbeResult(21, 80) })
        assertEquals(listOf(choices.last()), attempts)
        assertTrue(selected.reused)
        assertEquals(1, selected.attempts)
    }

    @Test fun stalePreferenceFallsBackToRankingWithoutRepeatingIt() = runBlocking {
        val choices = ProtonAwgSelection.candidates.take(3)
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val selected = ProtonAwgSelection.select(choices,
            mode = ProtonAwgSelection.Mode.LOWEST_LATENCY, preferred = choices[1],
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain-${attempts.size}") },
            verify = {
                when (attempts.size) {
                    1 -> throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.WARP)
                    2 -> ProtonMasqueChain.ProbeResult(20, 90)
                    else -> ProtonMasqueChain.ProbeResult(30, 70)
                }
            })
        assertEquals(listOf(choices[1], choices[0], choices[2]), attempts)
        assertEquals(choices[2], selected.candidate)
        assertEquals(2, selected.successful)
        assertFalse(selected.reused)
    }

    @Test fun cancelledRankingNeverPublishesPartialWinner() = runBlocking {
        var attempt = 0
        try {
            ProtonAwgSelection.select(ProtonAwgSelection.candidates.take(2),
                mode = ProtonAwgSelection.Mode.LOWEST_LATENCY,
                prepare = { ProtonMasqueChain.Prepared("outer", "chain-${++attempt}") },
                verify = {
                    if (attempt == 1) ProtonMasqueChain.ProbeResult(20, 80)
                    else throw CancellationException("cancel")
                })
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
        assertEquals(2, attempt)
    }

}
