package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.config.wireguard.WarpConfExporter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Bounded serial verification of existing WARP generator presets.
 * A candidate is accepted only after both probes succeed. */
internal object ProtonAwgSelection {
    data class Candidate(val endpoint: String, val variant: WarpConfExporter.Variant)
    class Selected(val candidate: Candidate, val prepared: ProtonMasqueChain.Prepared,
                   val latency: ProtonMasqueChain.ProbeResult, val attempts: Int) {
        override fun toString() = "ProtonAwgSelected(redacted config)"
    }
    class Exhausted(val attempted: Int, val warpFailures: Int, val protonFailures: Int) :
        IllegalStateException("No verified WARP chain ($attempted attempts; WARP: $warpFailures; Proton: $protonFailures)")

    val DEFAULT = Candidate("162.159.192.1:2408", WarpConfExporter.Variant.QUIC)
    // A short fixed subset of the existing generator's endpoint/port presets.
    // Do not probe arbitrary ranges or register a new account for each candidate.
    val candidates = listOf(
        DEFAULT,
        Candidate("162.159.192.1:500", WarpConfExporter.Variant.QUIC),
        Candidate("162.159.195.1:2408", WarpConfExporter.Variant.QUIC),
        Candidate("162.159.192.1:2408", WarpConfExporter.Variant.SIP),
        Candidate("162.159.192.1:500", WarpConfExporter.Variant.SIP),
        Candidate("162.159.195.1:2408", WarpConfExporter.Variant.SIP)
    )

    suspend fun select(
        choices: List<Candidate> = candidates,
        onAttempt: (Int, Int) -> Unit = { _, _ -> },
        prepare: suspend (Candidate) -> ProtonMasqueChain.Prepared,
        verify: suspend (ProtonMasqueChain.Prepared) -> ProtonMasqueChain.ProbeResult
    ): Selected {
        require(choices.isNotEmpty() && choices.size <= candidates.size &&
            choices.distinct().size == choices.size && choices.all { it in candidates })
        var warpFailures = 0
        var protonFailures = 0
        for ((index, candidate) in choices.withIndex()) {
            currentCoroutineContext().ensureActive()
            onAttempt(index + 1, choices.size)
            val prepared = prepare(candidate)
            currentCoroutineContext().ensureActive()
            val latency = try {
                verify(prepared)
            } catch (e: ProtonWarpProbe.Failure) {
                if (e.stage == ProtonWarpProbe.Stage.WARP) warpFailures++ else protonFailures++
                continue
            }
            currentCoroutineContext().ensureActive()
            return Selected(candidate, prepared, latency, index + 1)
        }
        throw Exhausted(choices.size, warpFailures, protonFailures)
    }
}
