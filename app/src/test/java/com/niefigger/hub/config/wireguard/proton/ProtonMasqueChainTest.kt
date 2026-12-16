package com.niefigger.hub.config.wireguard.proton

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class ProtonMasqueChainTest {
    private val proton = ProtonNativeExporter.Output(
        """{"type":"wireguard","tag":"test","peers":[{"address":"192.0.2.2"}],"private_key":"fixture"}""",
        listOf("10.2.0.1"))
    private val masque = """{"type":"masque","tag":"fixture","credentials":{"private_key":"MAA=","public_key":"MAA=","ipv4":"172.16.0.2/32"},"address":"192.0.2.1","port":443,"tls":{"insecure":false}}"""
    @Test fun graphHasOnlyTwoHopsAndNoDirectFallback() {
        val prepared = ProtonMasqueChain.compose(proton, masque)
        val json = JSONObject(prepared.chainJson)
        assertEquals("proxy", json.getJSONObject("route").getString("final"))
        assertEquals(1, json.getJSONArray("outbounds").length())
        assertEquals("warp-outer", json.getJSONArray("outbounds").getJSONObject(0).getString("tag"))
        val endpoint = json.getJSONArray("endpoints").getJSONObject(0)
        assertEquals("warp-outer", endpoint.getString("detour"))
        assertEquals("proxy", json.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("detour"))
        assertFalse(prepared.toString().contains("fixture"))
    }
    @Test fun probeOuterBeforeFullChain() = runBlocking {
        val prepared = ProtonMasqueChain.compose(proton, masque)
        val calls = mutableListOf<String>()
        val result = ProtonMasqueChain.verify(prepared) { config ->
            calls += config
            if (calls.size == 1) 23 else 81
        }
        assertEquals(listOf(prepared.outerJson, prepared.chainJson), calls)
        assertEquals(23, result.outerMs)
        assertEquals(81, result.endToEndMs)
    }
    @Test fun outerFailureStopsChainProbe() = runBlocking {
        var calls = 0
        val prepared = ProtonMasqueChain.compose(proton, masque)
        assertTrue(runCatching { ProtonMasqueChain.verify(prepared) { calls++; 0 } }.isFailure)
        assertEquals(1, calls)
    }
    @Test fun innerFailureNeverFallsBackToOuterOrDirect() = runBlocking {
        val prepared = ProtonMasqueChain.compose(proton, masque)
        val calls = mutableListOf<String>()
        val result = runCatching {
            ProtonMasqueChain.verify(prepared) { config ->
                calls += config
                if (calls.size == 1) 25 else 0
            }
        }
        assertTrue(result.isFailure)
        assertEquals(listOf(prepared.outerJson, prepared.chainJson), calls)
    }

    @Test fun sharedInnerValidationRejectsNativeSystemAndUnsupportedTransport() {
        val invalid = listOf(
            JSONObject(proton.endpointJson).put("system", true),
            JSONObject(proton.endpointJson).put("detour", "direct"),
            JSONObject(proton.endpointJson).put("listen_port", 51820),
            JSONObject(proton.endpointJson).put("transport", "proton_tcp"),
            JSONObject(proton.endpointJson).put("amnezia", JSONObject())
        )
        for (node in invalid) {
            val input = proton.copy(endpointJson = node.toString())
            assertTrue(runCatching { ProtonMasqueChain.validateInner(input) }.isFailure)
            assertTrue(runCatching { ProtonMasqueChain.compose(input, masque) }.isFailure)
        }
    }

    @Test fun numericPeerPolicyAvoidsCircularBootstrap() {
        for (host in listOf("192.0.2.2", "2001:db8::2")) {
            val node = JSONObject(proton.endpointJson)
            node.getJSONArray("peers").getJSONObject(0).put("address", host)
            assertEquals(host, ProtonMasqueChain.requireNumericPeer(node))
        }
        for (host in listOf("proton.example", "", "192.0.2.999", "fe80::1%wlan0")) {
            val node = JSONObject(proton.endpointJson)
            node.getJSONArray("peers").getJSONObject(0).put("address", host)
            assertTrue(runCatching { ProtonMasqueChain.validateInner(proton.copy(endpointJson = node.toString())) }.isFailure)
        }
    }

    @Test fun rejectsNestedOrUnverifiedOuter() {
        for (node in listOf(JSONObject(masque).put("detour", "proxy"),
            JSONObject(masque).put("profile", JSONObject()),
            JSONObject(masque).put("tls", JSONObject().put("insecure", true)))) {
            assertTrue(runCatching { ProtonMasqueChain.compose(proton, node.toString()) }.isFailure)
        }
    }
}
