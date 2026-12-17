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
        assertEquals(1, calls)
    }
}
