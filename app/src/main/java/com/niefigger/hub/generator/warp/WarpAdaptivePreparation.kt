package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
import com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity
import com.niefigger.hub.config.wireguard.proton.ProtonWarpProbe
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Explicit standalone selection, with one caller-owned account and seed.
 * Return the exact rendering that was verified, never regenerate a winner. */
internal object WarpAdaptivePreparation {
    enum class Stage { RENDER, ENDPOINT, PROBE }
    data class Rejection(val profile: String, val stage: Stage, val code: ProtonDiagnostics.Code)

    fun validate(settings: WarpGenerator.Settings) {
        require(settings.format == WarpGenerator.Format.AWG && settings.ipv6 &&
            !settings.excludeLan && settings.sites.isEmpty()) {
            "Adaptive WARP requires full dual-stack AWG routing"
        }
        require(settings.endpointMode == WarpPresets.EndpointMode.RANDOM &&
            settings.nativeProfile == null && settings.domain.isBlank() &&
            settings.i.all { it.isBlank() }) {
            "Adaptive WARP requires automatic endpoint and signature settings"
        }
        // The legacy INI exporter emits historical boolean syntax; do not claim
        // verification of a profile that the Hub INI reader cannot import.
        require(!settings.awg31Enabled || !settings.randomTrailers && !settings.disableCookies) {
            "Adaptive WARP does not support AWG 3.1 boolean overrides"
        }
    }

    suspend fun select(
        generator: WarpGenerator,
        account: WarpAccount,
        seed: WarpPresets.Seed,
        settings: WarpGenerator.Settings,
        mode: ProtonAwgSelection.Mode,
        preferred: ProtonAwgSelection.Candidate? = null,
        onAttempt: (Int, Int) -> Unit = { _, _ -> },
        onRejected: (Rejection) -> Unit = {},
        probe: suspend (String) -> Int = { ProtonNativeConnectivity.probeStandalone(it) }
    ): ProtonAwgSelection.StandaloneSelected<WarpGenerator.Rendered> {
        validate(settings)
        generator.validate(settings)
        val candidates = ProtonAwgSelection.pooledCandidates(generator.presets.nativeAwgDomains(), preferred)
        var profile = ""
        fun rejected(stage: Stage, code: ProtonDiagnostics.Code) = onRejected(Rejection(profile, stage, code))
        suspend fun <T> prepare(stage: Stage, block: () -> T): T = try {
            withContext(Dispatchers.Default) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rejected(stage, ProtonDiagnostics.Code.INVALID_CONFIG)
            throw e
        }
        return ProtonAwgSelection.selectStandalone(candidates, mode, preferred, onAttempt,
            prepare = { candidate ->
                profile = candidate.strategyLabel
                prepare(Stage.RENDER) {
                    generator.renderForEdit(account, seed, settings.copy(
                        endpointMode = WarpPresets.EndpointMode.CUSTOM,
                        customEndpoint = candidate.endpoint,
                        variant = candidate.variant,
                        nativeProfile = candidate.nativeProfile,
                        domain = candidate.nativeDomain.orEmpty()))
                }
            },
            verify = { rendered ->
                // Configuration construction failures are terminal, not network
                // failures. An invalid candidate must not be silently skipped.
                val config = prepare(Stage.ENDPOINT) {
                    ProtonNativeConnectivity.standaloneWarpConfig(rendered.output)
                }
                currentCoroutineContext().ensureActive()
                try {
                    probe(config).also {
                        if (it <= 0) rejected(Stage.PROBE, ProtonDiagnostics.Code.NATIVE_FAILURE)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val code = ProtonDiagnostics.classify(e)
                    rejected(Stage.PROBE, code)
                    throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.WARP, code)
                }
            })
    }
}
