package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonAwgChain
import com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics
import com.niefigger.hub.config.wireguard.proton.ProtonMasqueChain
import com.niefigger.hub.config.wireguard.proton.ProtonNativeExporter
import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.generator.warp.WarpApi
import com.niefigger.hub.generator.warp.WarpGenerator
import com.niefigger.hub.generator.warp.WarpPresets
import com.niefigger.hub.config.wireguard.model.WarpAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Use the existing WARP AWG generator, not MASQUE credentials.
 * A generated configuration is not proof of server/path compatibility. */
internal object ProtonAwgPreparation {
    class Session(readAsset: (String) -> String,
                  private val register: suspend (WarpApi.Connection) -> WarpAccount = { WarpApi.register(it) }) {
        private val generator = WarpGenerator(readAsset)
        private val mutex = Mutex()
        private var account: WarpAccount? = null
        // Hold the generated native domain constant for this session so the
        // cached strategy rechecks the same domain as well as the same endpoint.
        private var nativeSeed: WarpPresets.Seed? = null

        fun selectionCandidates(preferred: ProtonAwgSelection.Candidate?) =
            ProtonAwgSelection.pooledCandidates(generator.presets.nativeAwgDomains(), preferred)

        suspend fun prepare(proton: ProtonNativeExporter.Output,
                            connection: WarpApi.Connection = WarpApi.Connection.Direct,
                            candidate: ProtonAwgSelection.Candidate = ProtonAwgSelection.DEFAULT,
                            report: (ProtonDiagnostics.Entry) -> Unit = {}): ProtonMasqueChain.Prepared =
            mutex.withLock {
                require(ProtonAwgSelection.isSupportedCandidate(candidate)) { "Invalid WARP candidate" }
                ProtonMasqueChain.validateInner(proton)
                val settings = WarpGenerator.Settings(endpointMode = WarpPresets.EndpointMode.CUSTOM,
                    customEndpoint = candidate.endpoint, variant = candidate.variant)
                withContext(Dispatchers.Default) { generator.validate(settings) }
                currentCoroutineContext().ensureActive()
                val enrolled = account?.also { report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REUSED)) }
                    ?: run {
                        report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REGISTER))
                        val registered = try { register(connection) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) {
                            report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REGISTER_FAILED, ProtonDiagnostics.classify(e)))
                            throw e
                        }
                        registered.also {
                            account = it
                            report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REGISTERED))
                        }
                    }
                val prepared = withContext(Dispatchers.Default) {
                    val seed = if (candidate.nativeProfile == null) generator.presets.newSeed()
                    else nativeSeed ?: generator.presets.newSeed().also { nativeSeed = it }
                    val output = generator.render(enrolled, seed, settings)
                    ProtonAwgChain.compose(proton, ProtonParser.parse(ProtonParser.Source(output.fileName, output.text)),
                        candidate.nativeProfile, candidate.nativeDomain ?: seed.domain)
                }
                currentCoroutineContext().ensureActive()
                prepared
            }
    }
}
