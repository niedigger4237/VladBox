package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.generator.proton.ProtonMasquePreparation
import com.niefigger.hub.generator.warp.MasqueAccount
import com.niefigger.hub.generator.warp.MasqueKeys
import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.generator.warp.WarpApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtonMasquePreparationTest {
    private val keys = MasqueKeys.generate()
    private val peer = MasqueKeys.generate()
    private fun account() = MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
        "172.16.0.2", "2001:db8::2", "162.159.198.2", 443, "device-id", "secret-token")
    private fun proton(transport: String = "udp") = ProtonNativeExporter.Output(
        JSONObject().put("type", "wireguard").put("tag", "test")
            .put("transport", transport).put("private_key", "fixture")
            .put("peers", org.json.JSONArray().put(JSONObject().put("address", "192.0.2.2"))).toString(),
        listOf("10.2.0.1"))

    @Test fun defaultsUseH2AndSessionReusesAccount() = runBlocking {
        var calls = 0
        val session = ProtonMasquePreparation.Session { route ->
            assertEquals(WarpApi.Connection.LocalProxy, route)
            calls++
            account()
        }
        val first = session.prepare(proton(), connection = WarpApi.Connection.LocalProxy)
        val second = session.prepare(proton(), MasqueExporter.Settings(http = MasqueExporter.Http.H3))
        assertEquals(1, calls)
        val h2 = JSONObject(first.chainJson).getJSONArray("outbounds").getJSONObject(0)
        val h3 = JSONObject(second.chainJson).getJSONArray("outbounds").getJSONObject(0)
        assertTrue(h2.getBoolean("use_http2"))
        assertFalse(h3.getBoolean("use_http2"))
        assertEquals(h2.getJSONObject("credentials").getString("private_key"),
            h3.getJSONObject("credentials").getString("private_key"))
        assertFalse(first.chainJson.contains("secret-token"))
        assertFalse(first.chainJson.contains("device-id"))
        assertFalse(first.toString().contains(keys.privateKeyDer))
    }

    @Test fun hd3ReusesEnrolledAccountAcrossPathsButRejectsUnsafeDnsBeforeEnrollment() = runBlocking {
        val node = JSONObject(proton().endpointJson)
        node.put("address",org.json.JSONArray().put("10.2.0.2/32"))
        node.getJSONArray("peers").getJSONObject(0).put("port",51820)
            .put("allowed_ips",org.json.JSONArray().put("0.0.0.0/0"))
        val source = ProtonNativeExporter.Output(node.toString(), listOf("10.2.0.1"))
        var calls = 0
        val session = ProtonMasquePreparation.Session { calls++; account() }
        suspend fun prepare(input: ProtonNativeExporter.Output, http: MasqueExporter.Http): String {
            ProtonHandshake.checkSource(input)
            return ProtonHandshake.prepare(session.prepare(input, MasqueExporter.Settings(http = http))).chainJson
        }
        for (dns in listOf(emptyList(), listOf("1.1.1.1"), listOf("10.2.0.2"), listOf("10.2.0.1","10.2.0.3"))) {
            assertTrue(runCatching { prepare(source.copy(sourceDns = dns), MasqueExporter.Http.H2) }.isFailure)
        }
        assertEquals(0, calls)
        val dual = source.copy(sourceDns = listOf("2a07:b944::2:1", "10.2.0.1"))
        assertEquals(source, ProtonHandshake.checkSource(dual))
        assertEquals(2, dual.sourceDns.size)
        val multi = dual.copy(sourceDns = dual.sourceDns + "10.2.0.3")
        assertEquals(listOf("10.2.0.3"), ProtonHandshake.checkSource(multi, "10.2.0.3").sourceDns)
        for (bad in listOf("1.1.1.1", "10.2.0.2", "10.2.0.4", "2a07:b944::2:1")) {
            assertEquals(ProtonDiagnostics.Code.HD_DNS, (runCatching {
                ProtonHandshake.checkSource(multi, bad)
            }.exceptionOrNull() as HandshakeIssue).code)
        }
        session.prepare(source)
        for (http in listOf(MasqueExporter.Http.H2, MasqueExporter.Http.H3)) {
            val json = prepare(source,http)
            assertTrue(json.contains(ProtonHandshake.KEY))
            assertFalse(json.contains("secret-token") || json.contains("device-id"))
        }
        assertEquals(1, calls)
    }

    @Test fun invalidTransportNeverRegisters() = runBlocking {
        var calls = 0
        val session = ProtonMasquePreparation.Session { calls++; account() }
        try {
            session.prepare(proton("proton_tcp"))
            fail("Invalid transport accepted")
        } catch (_: IllegalArgumentException) {}
        assertEquals(0, calls)
    }

    @Test fun concurrentPreparationsDoNotEnrollTwice() = runBlocking {
        var calls = 0
        val session = ProtonMasquePreparation.Session {
            calls++
            kotlinx.coroutines.yield()
            account()
        }
        val first = async { session.prepare(proton()) }
        val second = async { session.prepare(proton()) }
        assertEquals(first.await().chainJson, second.await().chainJson)
        assertEquals(1, calls)
    }
}
