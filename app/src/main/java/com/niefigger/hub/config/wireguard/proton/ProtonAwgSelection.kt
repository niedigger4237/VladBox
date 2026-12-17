package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.config.wireguard.WarpConfExporter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.random.Random

/** Bounded serial verification of existing WARP generator presets.
 * A candidate is accepted only after both probes succeed. */
internal object ProtonAwgSelection {
    data class Candidate(val endpoint: String, val variant: WarpConfExporter.Variant,
                         val nativeProfile: ProtonNativeAwg.Profile? = null,
                         val nativeDomain: String? = null) {
        val strategyLabel: String get() = nativeProfile?.let { "NATIVE_" + it.name } ?: variant.name
    }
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

    val nativeCandidates = ProtonNativeAwg.Profile.entries.map { profile ->
        DEFAULT.copy(nativeProfile = profile)
    }

    // Preserve existing diagnostic IDs for legacy presets. Native profiles are
    // a bounded addition, not a cross product of every port and strategy.
    val diagnosticCandidates = candidates + nativeCandidates
    private fun tier(candidate: Candidate): Int = when {
        candidate.nativeProfile?.protocol == "quic" -> 0
        candidate.nativeProfile == null && candidate.variant == WarpConfExporter.Variant.QUIC -> 1
        candidate.nativeProfile != null -> 2
        else -> 3
    }
    val integratedCandidates = diagnosticCandidates.sortedBy(::tier)

    // Use the existing WARP generator's two established numeric prefixes
    // and the four known WARP UDP ports, not an arbitrary address scan.
    private val poolEndpoints = listOf("162.159.192.", "162.159.195.").flatMap { prefix ->
        (1..10).flatMap { last -> listOf(2408, 500, 1701, 4500).map { port -> "$prefix$last:$port" } }
    }
    private const val NATIVE_LIMIT = 10
    private const val TOTAL_LIMIT = NATIVE_LIMIT + 6

    fun isSupportedCandidate(candidate: Candidate): Boolean {
        if (candidate in diagnosticCandidates) return true
        val profile = candidate.nativeProfile ?: return false
        return candidate.variant == WarpConfExporter.Variant.QUIC && candidate.endpoint in poolEndpoints &&
            if (profile == ProtonNativeAwg.Profile.STUN) candidate.nativeDomain == null
            else candidate.nativeDomain?.let(ProtonNativeAwg::validDomain) == true
    }

    /** Generate a small, unique, bounded candidate set. The cached tuple is
     * carried forward only if still admitted by the same catalog. */
    fun pooledCandidates(domains: List<String>, preferred: Candidate? = null,
                         random: Random = Random.Default): List<Candidate> {
        val domainPool = domains.map { it.removeSuffix(".").lowercase(java.util.Locale.ROOT) }
            .filter(ProtonNativeAwg::validDomain).distinct()
        require(domainPool.isNotEmpty()) { "Empty native AWG domain catalog" }
        val profiles = listOf(ProtonNativeAwg.Profile.CHROME, ProtonNativeAwg.Profile.FIREFOX,
            ProtonNativeAwg.Profile.QUIC, ProtonNativeAwg.Profile.CHROME, ProtonNativeAwg.Profile.FIREFOX,
            ProtonNativeAwg.Profile.CHROME, ProtonNativeAwg.Profile.QUIC, ProtonNativeAwg.Profile.DNS,
            ProtonNativeAwg.Profile.STUN, ProtonNativeAwg.Profile.SIP)
        val endpoints = poolEndpoints.filter { it != DEFAULT.endpoint }.shuffled(random)
        val native = profiles.mapIndexed { index, profile ->
            Candidate(if (index == 0) DEFAULT.endpoint else endpoints[index - 1],
                WarpConfExporter.Variant.QUIC, profile,
                if (profile == ProtonNativeAwg.Profile.STUN) null else domainPool.random(random))
        }.toMutableList()
        if (preferred != null && preferred.nativeProfile != null && preferred !in native &&
            isSupportedCandidate(preferred) && (preferred.nativeProfile == ProtonNativeAwg.Profile.STUN ||
                preferred.nativeDomain in domainPool)) {
            // Replace a redundant candidate of the same strategy, preserving
            // at least one candidate of every profile and the hard attempt limit.
            val index = native.indexOfLast { it.nativeProfile == preferred.nativeProfile }
            if (index >= 0) native[index] = preferred
        }
        return (native + candidates).distinct().sortedBy(::tier)
    }

    suspend fun select(
        choices: List<Candidate> = candidates,
        mode: Mode = Mode.FIRST_VERIFIED,
        preferred: Candidate? = null,
        onAttempt: (Int, Int) -> Unit = { _, _ -> },
        prepare: suspend (Candidate) -> ProtonMasqueChain.Prepared,
        verify: suspend (ProtonMasqueChain.Prepared) -> ProtonMasqueChain.ProbeResult
    ): Selected {
        val (ordered, cached) = orderedChoices(choices, mode, preferred)
        var warpFailures = 0
        var protonFailures = 0
        var best: Selected? = null
        var successful = 0
        var attempted = 0
        for ((index, candidate) in ordered.withIndex()) {
            currentCoroutineContext().ensureActive()
            // Adaptive ranks within the first verified tier. A cached choice
            // is reverified once before any tier is considered.
            if (mode == Mode.ADAPTIVE && best?.let { tier(candidate) > tier(it.candidate) } == true) break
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

    private fun orderedChoices(choices: List<Candidate>, mode: Mode, preferred: Candidate?):
        Pair<List<Candidate>, Candidate?> {
        require(choices.isNotEmpty() && choices.size <= TOTAL_LIMIT &&
            choices.distinct().size == choices.size && choices.all(::isSupportedCandidate))
        val cached = preferred?.takeIf { it in choices }
        val remaining = choices.filter { it != cached }
        val ordered = listOfNotNull(cached) + if (mode == Mode.ADAPTIVE) {
            remaining.sortedBy(::tier)
        } else remaining
        return ordered to cached
    }

    class StandaloneSelected<T>(val candidate: Candidate, val prepared: T, val latencyMs: Int,
                                val attempts: Int, val successful: Int, val reused: Boolean) {
        override fun toString() = "WarpSelected(redacted config)"
    }

    class StandaloneExhausted(val attempted: Int, val failures: Int) :
        IllegalStateException("No verified WARP configuration ($attempted attempts; failures: $failures)")

    /** Verification is a single WARP probe. A preparation failure is terminal;
     * only an explicitly classified probe failure advances to another candidate. */
    suspend fun <T> selectStandalone(
        choices: List<Candidate>,
        mode: Mode = Mode.FIRST_VERIFIED,
        preferred: Candidate? = null,
        onAttempt: (Int, Int) -> Unit = { _, _ -> },
        prepare: suspend (Candidate) -> T,
        verify: suspend (T) -> Int
    ): StandaloneSelected<T> {
        val (ordered, cached) = orderedChoices(choices, mode, preferred)
        var best: StandaloneSelected<T>? = null
        var attempted = 0
        var successful = 0
        var failures = 0
        for (candidate in ordered) {
            currentCoroutineContext().ensureActive()
            if (mode == Mode.ADAPTIVE && best?.let { tier(candidate) > tier(it.candidate) } == true) break
            attempted++
            onAttempt(attempted, choices.size)
            val prepared = prepare(candidate)
            currentCoroutineContext().ensureActive()
            val latency = try {
                verify(prepared)
            } catch (e: ProtonWarpProbe.Failure) {
                if (e.stage != ProtonWarpProbe.Stage.WARP) throw e
                failures++
                continue
            }
            currentCoroutineContext().ensureActive()
            if (latency <= 0) {
                failures++
                continue
            }
            successful++
            val entry = StandaloneSelected(candidate, prepared, latency, attempted, successful, candidate == cached)
            if (mode == Mode.FIRST_VERIFIED || (mode == Mode.ADAPTIVE && candidate == cached)) return entry
            if (best?.let { latency < it.latencyMs } != false) best = entry
        }
        currentCoroutineContext().ensureActive()
        return best?.let { StandaloneSelected(it.candidate, it.prepared, it.latencyMs, attempted, successful, false) }
            ?: throw StandaloneExhausted(attempted, failures)
    }

}
