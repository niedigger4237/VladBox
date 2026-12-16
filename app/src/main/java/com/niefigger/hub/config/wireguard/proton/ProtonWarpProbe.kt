package com.niefigger.hub.config.wireguard.proton

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Test only the selected two-hop graph; no host-network fallback. */
internal object ProtonWarpProbe {
    enum class Stage { WARP, PROTON }
    class Failure(val stage: Stage, val code: ProtonDiagnostics.Code = ProtonDiagnostics.Code.UNKNOWN) : IllegalStateException(
        if (stage == Stage.WARP) "WARP connectivity probe failed" else "Proton end-to-end connectivity probe failed")

    fun config(raw: String, stage: Stage): String {
        val root = JSONObject(raw)
        require(root.keys().asSequence().all { it in setOf("outbounds", "endpoints", "route", "dns") })
        val route = root.getJSONObject("route")
        require(route.length() == 1 && route.getString("final") == ProtonMasqueChain.EXIT)
        val nodes = listOf("outbounds", "endpoints").flatMap { key ->
            root.optJSONArray(key)?.let { array -> (0 until array.length()).map(array::getJSONObject) }.orEmpty()
        }
        require(nodes.size == if (stage == Stage.WARP) 1 else 2)
        require(nodes.map { it.getString("tag") }.distinct().size == nodes.size)
        require(nodes.all { it.getString("type") in setOf("masque", "wireguard") && !it.optBoolean("system") })
        val exit = nodes.single { it.getString("tag") == ProtonMasqueChain.EXIT }
        if (stage == Stage.WARP) {
            require(!exit.has("detour"))
        } else {
            val outer = nodes.single { it.getString("tag") == ProtonMasqueChain.OUTER }
            require(exit.getString("type") == "wireguard" &&
                exit.getString("detour") == ProtonMasqueChain.OUTER && !outer.has("detour"))
        }
        val dns = root.optJSONObject("dns") ?: JSONObject()
            .put("servers", JSONArray().put(JSONObject().put("type", "udp").put("tag", "probe-dns")
                .put("server", "1.1.1.1").put("server_port", 53).put("detour", ProtonMasqueChain.EXIT)))
            .put("final", "probe-dns")
        val servers = dns.getJSONArray("servers")
        require(servers.length() > 0)
        require((0 until servers.length()).all { i ->
            servers.getJSONObject(i).getString("detour") == ProtonMasqueChain.EXIT
        })
        // Probe-only DNS defaults must not change the exported user configuration.
        root.put("dns", dns)
        root.put("log", JSONObject().put("disabled", true))
        return root.toString()
    }

    suspend fun verify(prepared: ProtonMasqueChain.Prepared,
                       report: (ProtonDiagnostics.Entry) -> Unit = {},
                       probe: suspend (String) -> Int): ProtonMasqueChain.ProbeResult {
        suspend fun run(raw: String, stage: Stage): Int {
            currentCoroutineContext().ensureActive()
            val warp = stage == Stage.WARP
            report(ProtonDiagnostics.Entry(if (warp) ProtonDiagnostics.Event.WARP_TEST else ProtonDiagnostics.Event.PROTON_TEST))
            return try {
                val ms = probe(config(raw, stage))
                currentCoroutineContext().ensureActive()
                if (ms <= 0) throw Failure(stage)
                report(ProtonDiagnostics.Entry(if (warp) ProtonDiagnostics.Event.WARP_OK else ProtonDiagnostics.Event.PROTON_OK, ms = ms))
                ms
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = ProtonDiagnostics.classify(e)
                report(ProtonDiagnostics.Entry(if (warp) ProtonDiagnostics.Event.WARP_FAILED else ProtonDiagnostics.Event.PROTON_FAILED, code))
                throw Failure(stage, code)
            }
        }
        val outer = run(prepared.outerJson, Stage.WARP)
        val chain = run(prepared.chainJson, Stage.PROTON)
        return ProtonMasqueChain.ProbeResult(outer, chain)
    }
}
