package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.config.wireguard.WarpConfExporter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Bounded serial verification of existing WARP generator presets.
 * A candidate is accepted only after both probes succeed. */
internal object ProtonAwgSelection {
    data class Candidate(val endpoint: String, val variant: WarpConfExporter.Variant,
                         val nativeProfile: ProtonNativeAwg.Profile? = null)
    enum class Mode { ADAPTIVE, FIRST_VERIFIED, LOWEST_LATENCY }
    class Selected(val candidate: Candidate, val prepared: ProtonMasqueChain.Prepared,
                   val latency: ProtonMasqueChain.ProbeResult, val attempts: Int,
                   val successful: Int, val reused: Boolean) {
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

    // Kept separate from the existing selection list until device integration is verified.
    val nativeCandidates = ProtonNativeAwg.Profile.entries.map { profile ->
        DEFAULT.copy(nativeProfile = profile)
    }

    suspend fun select(
        choices: List<Candidate> = candidates,
        mode: Mode = Mode.FIRST_VERIFIED,
        preferred: Candidate? = null,
        onAttempt: (Int, Int) -> Unit = { _, _ -> },
        prepare: suspend (Candidate) -> ProtonMasqueChain.Prepared,
        verify: suspend (ProtonMasqueChain.Prepared) -> ProtonMasqueChain.ProbeResult
    ): Selected {
        require(choices.isNotEmpty() && choices.size <= candidates.size &&
            choices.distinct().size == choices.size && choices.all { it in candidates })
        val cached = preferred?.takeIf { it in choices }
        val remaining = choices.filter { it != cached }
        val ordered = listOfNotNull(cached) + if (mode == Mode.ADAPTIVE) {
            remaining.filter { it.variant == WarpConfExporter.Variant.QUIC } +
                remaining.filter { it.variant == WarpConfExporter.Variant.SIP }
        } else remaining
        var warpFailures = 0
        var protonFailures = 0
        var best: Selected? = null
        var successful = 0
        var attempted = 0
        for ((index, candidate) in ordered.withIndex()) {
            currentCoroutineContext().ensureActive()
            // Adaptive only ranks within the first successful family.
            // A failed cached SIP candidate is not retried after the QUIC tier.
            if (mode == Mode.ADAPTIVE && candidate.variant == WarpConfExporter.Variant.SIP && best?.candidate?.variant == WarpConfExporter.Variant.QUIC) break
            attempted = index + 1
            onAttempt(attempted, choices.size)
            val prepared = prepare(candidate)
            currentCoroutineContext().ensureActive()
            val latency = try {
                verify(prepared)
            } catch (e: ProtonWarpProbe.Failure) {
                if (e.stage == ProtonWarpProbe.Stage.WARP) warpFailures++ else protonFailures++
                continue
            }
            currentCoroutineContext().ensureActive()
            successful++
            val entry = Selected(candidate, prepared, latency, index + 1, successful, candidate == cached)
            // A cached choice is always reverified. Only the explicit exhaustive
            // mode continues ranking after a successful cached probe.
            if (mode == Mode.FIRST_VERIFIED || (mode == Mode.ADAPTIVE && candidate == cached)) return entry
            val previous = best
            if (previous == null || latency.endToEndMs < previous.latency.endToEndMs ||
                (latency.endToEndMs == previous.latency.endToEndMs && latency.outerMs < previous.latency.outerMs)) {
                best = entry
            }
        }
        currentCoroutineContext().ensureActive()
        return best?.let { Selected(it.candidate, it.prepared, it.latency, attempted, successful, false) }
            ?: throw Exhausted(attempted, warpFailures, protonFailures)
    }
}
