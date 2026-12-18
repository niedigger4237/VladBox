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
            mode = ProtonAwgSelection.Mode.ADAPTIVE, preferred = choices.last(),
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

    @Test fun adaptiveMatchesObservedLogAndSkipsSipAfterQuicSuccess() = runBlocking {
        val choices = ProtonAwgSelection.candidates
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val selected = ProtonAwgSelection.select(choices,
            mode = ProtonAwgSelection.Mode.ADAPTIVE,
            onAttempt = { index, total -> progress += index to total },
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain-${attempts.size}") },
            verify = {
                when (attempts.size) {
                    1 -> throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.PROTON, ProtonDiagnostics.Code.TIMEOUT)
                    2 -> ProtonMasqueChain.ProbeResult(295, 573)
                    3 -> ProtonMasqueChain.ProbeResult(288, 524)
                    else -> error("SIP must not be tested after QUIC success")
                }
            })
        assertEquals(choices.take(3), attempts)
        assertEquals(choices[2], selected.candidate)
        assertEquals("chain-3", selected.prepared.chainJson)
        assertEquals(3, selected.attempts)
        assertEquals(2, selected.successful)
        assertEquals(listOf(1 to 6, 2 to 6, 3 to 6), progress)
        assertFalse(selected.reused)
    }

    @Test fun adaptiveRanksSipOnlyWhenEveryQuicFailsBothHopVerification() = runBlocking {
        val choices = ProtonAwgSelection.candidates
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val selected = ProtonAwgSelection.select(choices.reversed(),
            mode = ProtonAwgSelection.Mode.ADAPTIVE,
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain-${attempts.size}") },
            verify = {
                when (attempts.size) {
                    1, 2, 3 -> throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.PROTON)
                    4 -> ProtonMasqueChain.ProbeResult(50, 100)
                    5 -> ProtonMasqueChain.ProbeResult(45, 90)
                    else -> throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.WARP)
                }
            })
        assertEquals(choices.take(3).reversed() + choices.drop(3).reversed(), attempts)
        assertEquals(choices[4], selected.candidate)
        assertEquals(6, selected.attempts)
        assertEquals(2, selected.successful)
    }

    @Test fun adaptiveFailedCachedSipIsNotRepeated() = runBlocking {
        val choices = ProtonAwgSelection.candidates
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val selected = ProtonAwgSelection.select(choices,
            mode = ProtonAwgSelection.Mode.ADAPTIVE, preferred = choices[4],
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain") },
            verify = {
                if (attempts.size == 1) throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.WARP)
                ProtonMasqueChain.ProbeResult(20, 80)
            })
        assertEquals(listOf(choices[4]) + choices.take(3), attempts)
        assertEquals(4, selected.attempts)
        assertEquals(3, selected.successful)
        assertFalse(selected.reused)
    }

    @Test fun exhaustiveModeDoesNotShortCircuitWorkingCacheOrQuic() = runBlocking {
        val choices = ProtonAwgSelection.candidates
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val selected = ProtonAwgSelection.select(choices,
            mode = ProtonAwgSelection.Mode.LOWEST_LATENCY, preferred = choices[1],
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain") },
            verify = {
                if (attempts.last() == choices.last()) ProtonMasqueChain.ProbeResult(20, 40)
                else ProtonMasqueChain.ProbeResult(30, 90)
            })
        assertEquals(listOf(choices[1]) + choices.filter { it != choices[1] }, attempts)
        assertEquals(choices.last(), selected.candidate)
        assertEquals(6, selected.attempts)
        assertEquals(6, selected.successful)
        assertFalse(selected.reused)
    }

    @Test fun adaptiveCancellationNeverPublishesPartialQuicWinner() = runBlocking {
        var attempts = 0
        try {
            ProtonAwgSelection.select(mode = ProtonAwgSelection.Mode.ADAPTIVE,
                prepare = { attempts++; ProtonMasqueChain.Prepared("outer", "chain") },
                verify = {
                    if (attempts == 1) ProtonMasqueChain.ProbeResult(20, 80)
                    else throw CancellationException("cancel")
                })
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
        assertEquals(2, attempts)
    }

    @Test fun integratedAdaptiveRanksNativeQuicBeforeOtherTiers() = runBlocking {
        val choices = ProtonAwgSelection.integratedCandidates
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val nativeQuic = choices.filter { it.nativeProfile?.protocol == "quic" }
        assertEquals(12, choices.size)
        assertEquals(12, choices.distinct().size)
        val result = ProtonAwgSelection.select(choices, mode = ProtonAwgSelection.Mode.ADAPTIVE,
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain") },
            verify = { ProtonMasqueChain.ProbeResult(20, 100 - attempts.size) })
        assertEquals(nativeQuic, attempts)
        assertEquals(nativeQuic.last(), result.candidate)
    }

    @Test fun integratedAdaptiveFallsBackToLegacyWithoutRepeatingFailedNative() = runBlocking {
        val choices = ProtonAwgSelection.integratedCandidates
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val cached = choices.last { it.nativeProfile != null }
        val result = ProtonAwgSelection.select(choices, mode = ProtonAwgSelection.Mode.ADAPTIVE,
            preferred = cached,
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain") },
            verify = {
                if (attempts.last().nativeProfile != null) throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.WARP)
                ProtonMasqueChain.ProbeResult(20, 80)
            })
        assertEquals(listOf(cached) + choices.filter { it.nativeProfile?.protocol == "quic" } +
            ProtonAwgSelection.candidates.take(3), attempts)
        assertNull(result.candidate.nativeProfile)
    }

    @Test fun integratedSelectionCanVerifyAllNativeAndLegacyChoices() = runBlocking {
        val choices = ProtonAwgSelection.integratedCandidates
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val result = ProtonAwgSelection.select(choices, mode = ProtonAwgSelection.Mode.LOWEST_LATENCY,
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer", "chain") },
            verify = { ProtonMasqueChain.ProbeResult(30, 100 - attempts.size) })
        assertEquals(choices, attempts)
        assertEquals(12, result.successful)
        assertEquals(choices.last(), result.candidate)
    }

    @Test fun nativeDiagnosticUsesActualStrategyAndStableLegacyIds() {
        val legacy = ProtonAwgSelection.candidates.first()
        assertEquals(0, ProtonAwgSelection.diagnosticCandidates.indexOf(legacy))
        val native = ProtonAwgSelection.nativeCandidates.first { it.nativeProfile == ProtonNativeAwg.Profile.FIREFOX }
        val line = ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SELECTED,
            candidate = ProtonAwgSelection.diagnosticCandidates.indexOf(native)).line()
        assertTrue(line.endsWith("NATIVE_FIREFOX"))
    }

    @Test fun pooledCandidatesAreBoundedAndDiverse() {
        val domains = listOf("example.com", "example.org", "bad domain", "example.net")
        val a = ProtonAwgSelection.pooledCandidates(domains, random = kotlin.random.Random(1))
        val b = ProtonAwgSelection.pooledCandidates(domains, random = kotlin.random.Random(2))
        val native = a.filter { it.nativeProfile != null }
        assertEquals(16, a.size)
        assertEquals(10, native.size)
        assertEquals(10, native.map { it.endpoint }.distinct().size)
        assertEquals(ProtonNativeAwg.Profile.entries.toSet(), native.mapNotNull { it.nativeProfile }.toSet())
        assertEquals(ProtonAwgSelection.candidates.toSet(), a.filter { it.nativeProfile == null }.toSet())
        assertTrue(native.all { ProtonAwgSelection.isSupportedCandidate(it) })
        assertTrue(native.all { it.nativeDomain == null || it.nativeDomain in domains.filter { d -> d != "bad domain" } })
        assertNotEquals(a,b)
    }

    @Test fun pooledPreferenceRetainsExactTupleAndLimit() = runBlocking {
        val domains = listOf("example.com","example.org")
        val old = ProtonAwgSelection.pooledCandidates(domains, random = kotlin.random.Random(3))
            .first { it.nativeProfile == ProtonNativeAwg.Profile.FIREFOX }
        val choices = ProtonAwgSelection.pooledCandidates(domains, old, kotlin.random.Random(4))
        assertEquals(16, choices.size)
        assertTrue(old in choices)
        val attempts = mutableListOf<ProtonAwgSelection.Candidate>()
        val result = ProtonAwgSelection.select(choices, mode = ProtonAwgSelection.Mode.ADAPTIVE, preferred = old,
            prepare = { attempts += it; ProtonMasqueChain.Prepared("outer","chain") },
            verify = { ProtonMasqueChain.ProbeResult(20,80) })
        assertEquals(listOf(old), attempts)
        assertTrue(result.reused)
        assertFalse(ProtonAwgSelection.isSupportedCandidate(old.copy(endpoint = "192.0.2.1:2408")))
        assertFalse(ProtonAwgSelection.isSupportedCandidate(old.copy(nativeDomain = "bad domain")))
    }

    @Test fun pooledDiagnosticDoesNotPrintDomainOrUntrustedEndpoint() {
        val native = ProtonAwgSelection.pooledCandidates(listOf("example.com"), random = kotlin.random.Random(5)).first()
        val line = ProtonDiagnostics.Entry(ProtonDiagnostics.Event.CANDIDATE, pooledCandidate = native).line()
        assertTrue(line.contains(native.endpoint))
        assertTrue(line.contains(native.strategyLabel))
        assertFalse(line.contains("example.com"))
        assertEquals("CANDIDATE", ProtonDiagnostics.Entry(ProtonDiagnostics.Event.CANDIDATE,
            pooledCandidate = native.copy(endpoint = "secret")).line())
    }

}
