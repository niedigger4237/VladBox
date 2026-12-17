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
        probe: suspend (String) -> Int = { ProtonNativeConnectivity.probe(it) }
    ): ProtonAwgSelection.StandaloneSelected<WarpGenerator.Rendered> {
        validate(settings)
        generator.validate(settings)
        val candidates = ProtonAwgSelection.pooledCandidates(generator.presets.nativeAwgDomains(), preferred)
        return ProtonAwgSelection.selectStandalone(candidates, mode, preferred, onAttempt,
            prepare = { candidate ->
                withContext(Dispatchers.Default) {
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
                val config = withContext(Dispatchers.Default) {
                    ProtonNativeConnectivity.standaloneWarpConfig(rendered.output)
                }
                currentCoroutineContext().ensureActive()
                try {
                    probe(config)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.WARP, ProtonDiagnostics.classify(e))
                }
            })
    }
}
