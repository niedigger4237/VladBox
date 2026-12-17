package com.niefigger.hub.generator.warp

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WarpRegistrationTest {
    private val peer = Base64.toBase64String(ByteArray(32) { 7 })
    private fun registration() = JSONObject().put("result", JSONObject()
        .put("id", "test-account").put("token", "test-token"))
    private fun configuration() = JSONObject().put("result", JSONObject().put("config", JSONObject()
        .put("peers", JSONArray().put(JSONObject().put("public_key", peer)))
        .put("interface", JSONObject().put("addresses", JSONObject()
            .put("v4", "192.0.2.2").put("v6", "2001:db8::2")))))

    @Test fun registersExactlyOnceAndEnablesSameAccount() {
        val requests = mutableListOf<String>()
        var sentPublicKey = ""
        val account = WarpRegistration.register { method, endpoint, body, token ->
            requests += "$method $endpoint"
            when (method) {
                "POST" -> {
                    assertNull(token)
                    sentPublicKey = requireNotNull(body).getString("key")
                    registration()
                }
                "PATCH" -> {
                    assertEquals("test-token", token)
                    assertTrue(requireNotNull(body).getBoolean("warp_enabled"))
                    configuration()
                }
                else -> error("Unexpected method")
            }
        }
        assertEquals(listOf("POST reg", "PATCH reg/test-account"), requests)
        val secret = Base64.decode(account.privateKey)
        assertEquals(32, secret.size)
        assertEquals(sentPublicKey, Base64.toBase64String(X25519PrivateKeyParameters(secret, 0).generatePublicKey().encoded))
        assertEquals(peer, account.peerPublicKey)
        assertEquals("192.0.2.2", account.ipv4)
        assertEquals("2001:db8::2", account.ipv6)
    }

    @Test fun modernRegistrationUsesRawResponseAndOnlyOnePost() {
        val response = registration().getJSONObject("result")
            .put("config", configuration().getJSONObject("result").getJSONObject("config"))
        var requests = 0
        var publicKey = ""
        val account = WarpRegistration.registerModern { method, endpoint, body, token ->
            requests++
            assertEquals("POST", method)
            assertEquals("reg", endpoint)
            assertNull(token)
            val payload = requireNotNull(body)
            assertEquals("Android", payload.getString("type"))
            assertEquals("PC", payload.getString("model"))
            publicKey = payload.getString("key")
            response
        }
        assertEquals(1, requests)
        assertEquals(peer, account.peerPublicKey)
        assertEquals(publicKey, Base64.toBase64String(
            X25519PrivateKeyParameters(Base64.decode(account.privateKey), 0).generatePublicKey().encoded))
    }

    @Test fun modernMissingConfigDoesNotRetryOrActivate() {
        var requests = 0
        assertThrows(IllegalArgumentException::class.java) {
            WarpRegistration.registerModern { method, _, _, _ ->
                requests++
                assertEquals("POST", method)
                registration().getJSONObject("result")
            }
        }
        assertEquals(1, requests)
    }

    @Test fun failedPostDoesNotRetryOrPatch() {
        var requests = 0
        try {
            WarpRegistration.register { method, _, _, _ ->
                requests++
                assertEquals("POST", method)
                throw IOException("Connection lost")
            }
            fail("Expected failure")
        } catch (_: IOException) {
            assertEquals(1, requests)
        }
    }

    @Test fun failedPatchDoesNotRegisterAgain() {
        val methods = mutableListOf<String>()
        try {
            WarpRegistration.register { method, _, _, _ ->
                methods += method
                if (method == "POST") registration() else throw IOException("PATCH failed")
            }
            fail("Expected failure")
        } catch (_: IOException) {
            assertEquals(listOf("POST", "PATCH"), methods)
        }
    }
}
