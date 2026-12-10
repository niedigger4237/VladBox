package com.niefigger.hub.generator.warp

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom

class WarpAccountValidationTest {
    private fun rejects(block: () -> Unit): IllegalArgumentException {
        try {
            block()
            fail("Expected invalid account data")
        } catch (e: IllegalArgumentException) {
            return e
        }
        error("Unreachable")
    }

    @Test fun acceptsValidIpv4AndIpv6WithOptionalPrefixes() {
        for (value in listOf("172.16.0.2", "172.16.0.2/32", "192.0.2.2/24")) {
            assertEquals(value, WarpAccountValidation.ipv4(value))
        }
        for (value in listOf("2606:4700:110:abcd::2", "2001:db8::2/128",
            "2001:DB8:0:0:0:0:0:2", "2001:db8::/64", "::2")) {
            assertEquals(value, WarpAccountValidation.ipv6(value))
        }
    }

    @Test fun rejectsMalformedIpv4WithoutDnsResolution() {
        for (value in listOf("", "example.com", "127.0.0.1", "0.0.0.0", "224.0.0.1",
            "192.0.2.256", "192.00.2.2", "192.0.2", "192.0.2.2/33", "192.0.2.2/0",
            "192.0.2.2/", "192.0.2.2/32/32", "192.0.2.2\nDNS = 1.1.1.1",
            "2001:db8::2")) {
            rejects { WarpAccountValidation.ipv4(value) }
        }
    }

    @Test fun rejectsMalformedIpv6WithoutDnsResolution() {
        for (value in listOf("", "::", "::1", "0:0:0:0:0:0:0:1", "ff02::1",
            "2001:db8:::2", "2001::db8::2", "2001:db8:2", "2001:db8::xyz",
            "2001:db8::2%eth0", "[2001:db8::2]", "::ffff:192.0.2.2", "::ffff:c000:202",
            "2001:db8::2/129", "2001:db8::2/0", "2001:db8::2/", "2001:db8::2\r",
            "1:2:3:4:5:6:7:8::", "192.0.2.2")) {
            rejects { WarpAccountValidation.ipv6(value) }
        }
    }

    @Test fun validatesCanonicalWireGuardPeerKeyAndRejectsLowOrderKeys() {
        val random = SecureRandom()
        val local = X25519PrivateKeyParameters(random)
        val valid = Base64.toBase64String(X25519PrivateKeyParameters(random).generatePublicKey().encoded)
        assertEquals(valid, WarpAccountValidation.peerKey(valid, local))
        val zero = Base64.toBase64String(ByteArray(32))
        val one = Base64.toBase64String(ByteArray(32).apply { this[0] = 1 })
        for (value in listOf(zero, one, valid.dropLast(1), " $valid", "$valid\n",
            Base64.toBase64String(ByteArray(31)), "not-a-key")) {
            val failure = rejects { WarpAccountValidation.peerKey(value, local) }
            assertEquals("Invalid WARP peer public key", failure.message)
        }
    }

    @Test fun rejectsInvalidApiResultAndNonStringFields() {
        rejects { WarpAccountValidation.result(JSONObject().put("success", false).put("result", JSONObject())) }
        rejects { WarpAccountValidation.result(JSONObject()) }
        rejects { WarpAccountValidation.stringField(JSONObject().put("token", 123), "token") }
        rejects { WarpAccountValidation.stringField(JSONObject().put("token", JSONObject.NULL), "token") }
        val secret = "test-secret\r\nInjected: header"
        val failure = rejects { WarpAccountValidation.token(secret) }
        assertFalse(failure.message.orEmpty().contains("test-secret"))
        rejects { WarpAccountValidation.id("../other-account") }
        assertEquals("test-account", WarpAccountValidation.id("test-account"))
        assertEquals("test-token", WarpAccountValidation.token("test-token"))
    }

    @Test fun invalidRegistrationStopsBeforePatch() {
        var requests = 0
        rejects {
            WarpRegistration.register { method, _, _, _ ->
                requests++
                assertEquals("POST", method)
                JSONObject().put("result", JSONObject().put("id", "test-account").put("token", "bad token"))
            }
        }
        assertEquals(1, requests)
    }

    @Test fun invalidAddressesCannotBecomeAccountOrTriggerAnotherPost() {
        val methods = mutableListOf<String>()
        val peer = Base64.toBase64String(X25519PrivateKeyParameters(SecureRandom()).generatePublicKey().encoded)
        rejects {
            WarpRegistration.register { method, _, _, _ ->
                methods += method
                if (method == "POST") JSONObject().put("result", JSONObject()
                    .put("id", "test-account").put("token", "test-token"))
                else JSONObject().put("result", JSONObject().put("config", JSONObject()
                    .put("peers", org.json.JSONArray().put(JSONObject().put("public_key", peer)))
                    .put("interface", JSONObject().put("addresses", JSONObject()
                        .put("v4", "192.0.2.2").put("v6", "invalid-address")))))
            }
        }
        assertEquals(listOf("POST", "PATCH"), methods)
    }
}
