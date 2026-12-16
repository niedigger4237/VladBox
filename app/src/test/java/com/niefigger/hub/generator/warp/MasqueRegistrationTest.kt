package com.niefigger.hub.generator.warp

import org.bouncycastle.asn1.sec.ECPrivateKey
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class MasqueRegistrationTest {
    private fun registration() = JSONObject().put("id", "device-id").put("token", "device-token")
    private fun enrollment(peer: String = MasqueKeys.generate().publicKeyDer) = JSONObject()
        .put("config", JSONObject()
            .put("interface", JSONObject().put("addresses", JSONObject()
                .put("v4", "172.16.0.2").put("v6", "2001:db8::2")))
            .put("peers", JSONArray().put(JSONObject().put("public_key", peer)
                .put("endpoint", JSONObject().put("v4", "162.159.198.1:0")
                    .put("ports", JSONArray().put(443))))))

    @Test fun sec1AndSpkiAgreeAndPemNormalizes() {
        val keys = MasqueKeys.generate()
        val privateKey = ECPrivateKey.getInstance(Base64.decode(keys.privateKeyDer))
        val publicKey = SubjectPublicKeyInfo.getInstance(Base64.decode(keys.publicKeyDer))
        assertArrayEquals(privateKey.publicKey.bytes, publicKey.publicKeyData.bytes)
        assertEquals(keys.privateKeyDer, MasqueKeys.validatePrivateKey(keys.privateKeyDer))
        assertEquals(keys.publicKeyDer, MasqueKeys.normalizePublicKey(
            "-----BEGIN PUBLIC KEY-----\n" + keys.publicKeyDer + "\n-----END PUBLIC KEY-----"))
        assertThrows(IllegalArgumentException::class.java) { MasqueKeys.normalizePublicKey("AAAA") }
        assertThrows(IllegalArgumentException::class.java) { MasqueKeys.validatePrivateKey(keys.publicKeyDer) }
        assertFalse(keys.toString().contains(keys.privateKeyDer))
    }

    @Test fun enrollsOneDeviceWithOnlyPublicKeysAndSeparateP256Credentials() {
        val requests = mutableListOf<String>()
        val server = MasqueKeys.generate()
        var publicKey = ""
        val result = MasqueRegistration.register { method, endpoint, body, token ->
            requests += "$method $endpoint"
            val payload = requireNotNull(body)
            if (method == "POST") {
                assertEquals(32, Base64.decode(payload.getString("key")).size)
                assertEquals("Android", payload.getString("type"))
                assertNull(token)
                registration()
            } else {
                assertEquals("device-token", token)
                assertEquals("secp256r1", payload.getString("key_type"))
                assertEquals("masque", payload.getString("tunnel_type"))
                publicKey = payload.getString("key")
                assertEquals(publicKey, MasqueKeys.normalizePublicKey(publicKey))
                enrollment(server.publicKeyDer)
            }
        }
        assertEquals(listOf("POST reg", "PATCH reg/device-id"), requests)
        assertEquals(server.publicKeyDer, result.serverPublicKeyDer)
        assertEquals("162.159.198.1", result.server)
        assertEquals(443, result.port)
        assertArrayEquals(ECPrivateKey.getInstance(Base64.decode(result.privateKeyDer)).publicKey.bytes,
            SubjectPublicKeyInfo.getInstance(Base64.decode(publicKey)).publicKeyData.bytes)
        assertFalse(result.toString().contains(result.privateKeyDer))
        assertFalse(result.toString().contains(result.token))
    }

    @Test fun failureAfterPostNeverCreatesAnotherDevice() {
        val methods = mutableListOf<String>()
        assertThrows(IOException::class.java) {
            MasqueRegistration.register { method, _, _, _ ->
                methods += method
                if (method == "POST") registration() else throw IOException("lost response")
            }
        }
        assertEquals(listOf("POST", "PATCH"), methods)
    }

    @Test fun invalidServerKeyAndMissingAddressAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            MasqueRegistration.register { method, _, _, _ ->
                if (method == "POST") registration() else enrollment("AAAA")
            }
        }
        val response = enrollment()
        response.getJSONObject("config").getJSONObject("interface").put("addresses", JSONObject())
        assertThrows(IllegalArgumentException::class.java) {
            MasqueRegistration.register { method, _, _, _ ->
                if (method == "POST") registration() else response
            }
        }
    }

    @Test fun warpEnabledFlagDoesNotGateMasqueEnrollment() {
        for (flag in listOf(null, false, true)) {
            val server = MasqueKeys.generate()
            val response = enrollment(server.publicKeyDer)
            if (flag != null) response.put("warp_enabled", flag)
            val requests = mutableListOf<String>()
            val account = MasqueRegistration.register { method, endpoint, _, _ ->
                requests += "$method $endpoint"
                if (method == "POST") registration() else response
            }
            assertEquals(listOf("POST reg", "PATCH reg/device-id"), requests)
            assertEquals(server.publicKeyDer, account.serverPublicKeyDer)
            assertEquals("162.159.198.1", account.server)
            assertTrue(MasqueExporter.render(account, MasqueExporter.Settings()).text.isNotBlank())
        }
    }

    @Test fun missingEndpointOrRejectedEnrollmentStillFails() {
        val missing = enrollment().put("warp_enabled", false)
        missing.getJSONObject("config").getJSONArray("peers").getJSONObject(0).remove("endpoint")
        val rejected = enrollment().put("success", false)
        for (response in listOf(missing, rejected, enrollment("AAAA").put("warp_enabled", false))) {
            val methods = mutableListOf<String>()
            assertThrows(IllegalArgumentException::class.java) {
                MasqueRegistration.register { method, _, _, _ ->
                    methods += method
                    if (method == "POST") registration() else response
                }
            }
            assertEquals(listOf("POST", "PATCH"), methods)
        }
    }

    @Test fun separateCacheRoundTripAndCrossProtocolRejection() {
        val original = MasqueRegistration.register { method, _, _, _ ->
            if (method == "POST") registration() else enrollment()
        }
        val encoded = MasqueAccountCodec.encode(original)
        try {
            val decoded = MasqueAccountCodec.decode(encoded)
            assertEquals(original.privateKeyDer, decoded.privateKeyDer)
            assertEquals(original.serverPublicKeyDer, decoded.serverPublicKeyDer)
            assertEquals(original.token, decoded.token)
            assertEquals(original.server, decoded.server)
            assertThrows(IllegalStateException::class.java) { WarpAccountCodec.decode(encoded) }
            assertThrows(IllegalStateException::class.java) { MasqueAccountCodec.decode(byteArrayOf(1)) }
        } finally { encoded.fill(0) }
    }
}
