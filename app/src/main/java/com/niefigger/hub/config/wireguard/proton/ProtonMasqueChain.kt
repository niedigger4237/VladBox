package com.niefigger.hub.config.wireguard.proton

import org.json.JSONArray
import org.json.JSONObject

/** Explicit two-hop configuration. Registration belongs to the caller and must
 * finish before any chain probe starts. Never silently route through direct. */
internal object ProtonMasqueChain {
    const val OUTER = "warp-outer"
    const val EXIT = "proxy"

    class Prepared(val outerJson: String, val chainJson: String) {
        override fun toString() = "ProtonMasquePrepared(redacted)"
    }

    data class ProbeResult(val outerMs: Int, val endToEndMs: Int) {
        init { require(outerMs > 0 && endToEndMs > 0) }
    }

    fun compose(proton: ProtonNativeExporter.Output, masqueJson: String): Prepared {
        val outer = JSONObject(masqueJson)
        require(outer.opt("type") == "masque" && outer.optJSONObject("credentials") != null) {
            "Pre-enrolled MASQUE credentials required"
        }
        require(!outer.has("profile") && !outer.has("detour") && !outer.optBoolean("system") &&
            !outer.optBoolean("use_l4_proxy") && !outer.optJSONObject("tls").let { it?.optBoolean("insecure") == true }) {
            "Unsupported MASQUE chain options"
        }
        com.niefigger.hub.fmt.config.MasqueImport.validate(outer)
        val peer = JSONObject(proton.endpointJson)
        require(peer.opt("type") == "wireguard" && !peer.has("detour") &&
            !peer.has("amnezia") && peer.optInt("listen_port") == 0 &&
            peer.optJSONArray("peers")?.length() == 1) { "Invalid Proton chain endpoint" }
        require(peer.optString("transport", "udp") in setOf("", "udp")) {
            "Initial chain supports plain Proton UDP only"
        }
        outer.put("tag", OUTER)
        peer.put("tag", EXIT).put("detour", OUTER)
        val fragment = JSONObject(proton.configFragment())
            .put("endpoints", JSONArray().put(peer))
            .put("outbounds", JSONArray().put(outer))
            .put("route", JSONObject().put("final", EXIT))
        fragment.optJSONObject("dns")?.optJSONArray("servers")?.let { servers ->
            for (i in 0 until servers.length()) servers.getJSONObject(i).put("detour", EXIT)
        }
        val outerOnly = JSONObject().put("outbounds", JSONArray().put(JSONObject(outer.toString()).put("tag", EXIT)))
            .put("route", JSONObject().put("final", EXIT))
        return Prepared(outerOnly.toString(2), fragment.toString(2))
    }

    /** Caller supplies a native-core HTTPS probe bound to each exact config.
     * It must not retry with direct networking or return ICMP timings. */
    suspend fun verify(prepared: Prepared, probe: suspend (String) -> Int): ProbeResult {
        val outer = probe(prepared.outerJson)
        require(outer > 0) { "MASQUE connectivity probe failed" }
        val chain = probe(prepared.chainJson)
        require(chain > 0) { "Proton end-to-end connectivity probe failed" }
        return ProbeResult(outer, chain)
    }
}
