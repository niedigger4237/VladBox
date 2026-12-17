package com.niefigger.hub.config.wireguard.proton

import org.json.JSONArray
import org.json.JSONObject

/** Pure composition of the already generated outer WireGuard configuration. */
internal object ProtonAwgChain {
    fun compose(proton: ProtonNativeExporter.Output, warp: ProtonParser.Config,
                nativeProfile: ProtonNativeAwg.Profile? = null, nativeDomain: String = ""): ProtonMasqueChain.Prepared {
        val inner = ProtonMasqueChain.validateInner(proton)
        val outer = outerEndpoint(warp, nativeProfile, nativeDomain)
        inner.put("tag", ProtonMasqueChain.EXIT).put("detour", ProtonMasqueChain.OUTER)
        val chain = JSONObject(proton.configFragment())
            .put("endpoints", JSONArray().put(outer).put(inner))
            .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT))
        chain.optJSONObject("dns")?.optJSONArray("servers")?.let { servers ->
            for (i in 0 until servers.length()) servers.getJSONObject(i).put("detour", ProtonMasqueChain.EXIT)
        }
        return ProtonMasqueChain.Prepared(outerOnly(outer), chain.toString(2))
    }

    /** The same virtual WARP endpoint used by the chain, without an inner Proton peer.
     * This is a config fragment, not evidence of connectivity. */
    fun standalone(warp: ProtonParser.Config, nativeProfile: ProtonNativeAwg.Profile? = null,
                   nativeDomain: String = ""): String = outerOnly(outerEndpoint(warp, nativeProfile, nativeDomain))

    private fun outerOnly(outer: JSONObject): String = JSONObject()
        .put("endpoints", JSONArray().put(JSONObject(outer.toString()).put("tag", ProtonMasqueChain.EXIT)))
        .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT)).toString(2)

    private fun outerEndpoint(warp: ProtonParser.Config, nativeProfile: ProtonNativeAwg.Profile?,
                              nativeDomain: String): JSONObject {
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
        if (nativeProfile != null) ProtonNativeAwg.applyGenerated(amnezia, nativeProfile, nativeDomain)
        val outer = JSONObject().put("type", "wireguard").put("tag", ProtonMasqueChain.OUTER)
            .put("address", JSONArray(warp.addresses)).put("private_key", warp.privateKey)
            .put("mtu", warp.mtu ?: 1280).put("amnezia", amnezia)
            .put("peers", JSONArray().put(JSONObject().put("address", warp.host)
                .put("port", warp.port).put("public_key", warp.publicKey)
                .put("allowed_ips", JSONArray(warp.allowedIps))
                .put("persistent_keepalive_interval", warp.keepalive ?: 0)))
        ProtonMasqueChain.requireNumericPeer(outer)
        return outer
    }
}
