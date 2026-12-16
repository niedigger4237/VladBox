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
}
