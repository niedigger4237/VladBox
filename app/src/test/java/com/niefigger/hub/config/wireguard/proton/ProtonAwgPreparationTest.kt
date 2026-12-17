package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.generator.proton.ProtonAwgPreparation
import com.niefigger.hub.config.wireguard.model.WarpAccount
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.bouncycastle.util.encoders.Base64

class ProtonAwgPreparationTest {
    private fun key(n: Int) = Base64.toBase64String(ByteArray(32) { n.toByte() })
    private fun asset(name: String) =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    @Test fun existingGeneratorProducesTwoEndpointsAndReusesWireGuardAccount() = runBlocking {
        var calls = 0
        val session = ProtonAwgPreparation.Session(::asset) {
            calls++
            WarpAccount(key(1), key(2), "172.16.0.2/32", "2001:db8::2/128")
        }
        val proton = ProtonNativeExporter.Output(JSONObject().put("type", "wireguard").put("tag", "proton")
            .put("private_key", key(3)).put("peers", org.json.JSONArray().put(JSONObject().put("address", "192.0.2.2"))).toString(), listOf("10.2.0.1"))
        val prepared = session.prepare(proton)
        val chain = JSONObject(prepared.chainJson)
        val endpoints = chain.getJSONArray("endpoints")
        assertEquals(2, endpoints.length())
        val outer = endpoints.getJSONObject(0)
        val inner = endpoints.getJSONObject(1)
        assertEquals("wireguard", outer.getString("type"))
        assertTrue(outer.has("amnezia"))
        assertEquals(key(1), outer.getString("private_key"))
        assertEquals(key(3), inner.getString("private_key"))
        assertEquals(outer.getString("tag"), inner.getString("detour"))
        assertEquals(inner.getString("tag"), chain.getJSONObject("route").getString("final"))
        assertEquals(inner.getString("tag"), chain.getJSONObject("dns").getJSONArray("servers")
            .getJSONObject(0).getString("detour"))
        assertEquals(1, JSONObject(prepared.outerJson).getJSONArray("endpoints").length())
        session.prepare(proton)
        var nativeDomain: String? = null
        for (candidate in ProtonAwgSelection.nativeCandidates) {
            val native = session.prepare(proton, candidate = candidate)
            val outerOnly = JSONObject(native.outerJson).getJSONArray("endpoints").getJSONObject(0)
            val nodes = JSONObject(native.chainJson).getJSONArray("endpoints")
            val masked = nodes.getJSONObject(0).getJSONObject("amnezia")
            val profile = requireNotNull(candidate.nativeProfile)
            assertEquals(profile.protocol, masked.getString("ip"))
            assertEquals(profile.browser, masked.optString("ib"))
            assertFalse(masked.has("i1"))
            assertFalse(masked.has("i2"))
            if (profile.protocol != "stun") {
                val domain = masked.getString("id")
                nativeDomain?.let { assertEquals(it, domain) }
                nativeDomain = domain
            }
            assertEquals(masked.toString(), outerOnly.getJSONObject("amnezia").toString())
            assertEquals(key(1), nodes.getJSONObject(0).getString("private_key"))
            assertFalse(nodes.getJSONObject(1).has("amnezia"))
            assertEquals(key(3), nodes.getJSONObject(1).getString("private_key"))
        }
        val candidate = session.selectionCandidates(null).first()
        val selected = session.prepare(proton, candidate = candidate)
        val node = JSONObject(selected.chainJson).getJSONArray("endpoints").getJSONObject(0)
        val peer = node.getJSONArray("peers").getJSONObject(0)
        assertEquals(candidate.endpoint, peer.getString("address") + ":" + peer.getInt("port"))
        assertEquals(candidate.nativeDomain, node.getJSONObject("amnezia").getString("id"))
        assertEquals(1, calls)
    }
}
