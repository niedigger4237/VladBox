package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.generator.warp.WarpApi
import com.niefigger.hub.generator.warp.WarpGenerator
import com.niefigger.hub.generator.warp.WarpPresets
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.config.wireguard.model.WarpAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Use the existing WARP AWG generator, not MASQUE credentials.
 * A generated configuration is not proof of server/path compatibility. */
internal object ProtonAwgPreparation {
    class Session(readAsset: (String) -> String,
                  private val register: suspend (WarpApi.Connection) -> WarpAccount = { WarpApi.register(it) }) {
        private val generator = WarpGenerator(readAsset)
        private val mutex = Mutex()
        private var account: WarpAccount? = null

        suspend fun prepare(proton: ProtonNativeExporter.Output,
                            connection: WarpApi.Connection = WarpApi.Connection.Direct,
                            candidate: ProtonAwgSelection.Candidate = ProtonAwgSelection.DEFAULT,
                            report: (ProtonDiagnostics.Entry) -> Unit = {}): ProtonMasqueChain.Prepared =
            mutex.withLock {
                validateInner(proton)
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
                    val output = generator.render(enrolled, generator.presets.newSeed(), settings)
                    compose(proton, ProtonParser.parse(ProtonParser.Source(output.fileName, output.text)))
                }
                currentCoroutineContext().ensureActive()
                prepared
            }
    }

    private fun validateInner(proton: ProtonNativeExporter.Output): JSONObject =
        JSONObject(proton.endpointJson).also { peer ->
            require(peer.optString("type") == "wireguard" && !peer.has("detour") &&
                !peer.has("amnezia") && !peer.optBoolean("system") && peer.optInt("listen_port") == 0 &&
                peer.optJSONArray("peers")?.length() == 1 &&
                peer.optString("transport", "udp") in setOf("", "udp")) { "Invalid Proton UDP endpoint" }
        }

    fun compose(proton: ProtonNativeExporter.Output, warp: ProtonParser.Config): ProtonMasqueChain.Prepared {
        val inner = validateInner(proton)
        require(warp.allowedIps.contains("0.0.0.0/0") && warp.allowedIps.contains("::/0"))
        require(warp.awg.isNotEmpty()) { "WARP AWG configuration required" }
        // The default generator only emits the supported fields below. Refuse
        // unfamiliar fields rather than silently changing a generated profile.
        val numeric = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4")
        val strings = setOf("h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5")
        require(warp.awg.keys.all { it in numeric || it in strings })
        val amnezia = JSONObject()
        warp.awg.forEach { (key, value) ->
            if (key in numeric) amnezia.put(key, value.toInt().also { require(it >= 0) })
            else amnezia.put(key, value)
        }
        val outer = JSONObject().put("type", "wireguard").put("tag", ProtonMasqueChain.OUTER)
            .put("address", JSONArray(warp.addresses)).put("private_key", warp.privateKey)
            .put("mtu", warp.mtu ?: 1280).put("amnezia", amnezia)
            .put("peers", JSONArray().put(JSONObject().put("address", warp.host)
                .put("port", warp.port).put("public_key", warp.publicKey)
                .put("allowed_ips", JSONArray(warp.allowedIps))
                .put("persistent_keepalive_interval", warp.keepalive ?: 0)))
        inner.put("tag", ProtonMasqueChain.EXIT).put("detour", ProtonMasqueChain.OUTER)
        val chain = JSONObject(proton.configFragment())
            .put("endpoints", JSONArray().put(outer).put(inner))
            .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT))
        chain.optJSONObject("dns")?.optJSONArray("servers")?.let { servers ->
            for (i in 0 until servers.length()) servers.getJSONObject(i).put("detour", ProtonMasqueChain.EXIT)
        }
        val outerOnly = JSONObject().put("endpoints", JSONArray().put(JSONObject(outer.toString())
            .put("tag", ProtonMasqueChain.EXIT)))
            .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT))
        return ProtonMasqueChain.Prepared(outerOnly.toString(2), chain.toString(2))
    }
}
