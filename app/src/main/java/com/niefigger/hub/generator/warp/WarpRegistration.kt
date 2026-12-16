package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import java.security.SecureRandom
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal object WarpRegistration {
    fun register(request: (String, String, JSONObject?, String?) -> JSONObject): WarpAccount =
        registerInternal(false, request)

    /** The modern Android registration response contains the configuration itself. */
    fun registerModern(request: (String, String, JSONObject?, String?) -> JSONObject): WarpAccount =
        registerInternal(true, request)

    private fun timestamp(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

    internal fun modernPayload(publicKey: String = Base64.toBase64String(
        X25519PrivateKeyParameters(SecureRandom()).generatePublicKey().encoded)): JSONObject =
        JSONObject().put("install_id", "").put("tos", timestamp()).put("key", publicKey)
            .put("fcm_token", "").put("type", "Android").put("locale", "en_US").put("model", "PC")

    internal fun modernResult(response: JSONObject): JSONObject {
        require(response.opt("success") != false) { "Cloudflare API rejected the request" }
        return if (response.has("result")) WarpAccountValidation.result(response) else response
    }

    private fun registerInternal(modern: Boolean,
                                 request: (String, String, JSONObject?, String?) -> JSONObject): WarpAccount {
        val key = X25519PrivateKeyParameters(SecureRandom())
        val secret = key.encoded
        try {
            val pub = Base64.toBase64String(key.generatePublicKey().encoded)
            val payload = if (modern) modernPayload(pub) else JSONObject()
                .put("install_id", "").put("tos", timestamp()).put("key", pub)
                .put("fcm_token", "").put("type", "ios").put("locale", "en_US")
            val response = request("POST", "reg", payload, null)
            val registration = if (modern) modernResult(response) else WarpAccountValidation.result(response)
            val id = WarpAccountValidation.id(WarpAccountValidation.stringField(registration, "id"))
            val token = WarpAccountValidation.token(WarpAccountValidation.stringField(registration, "token"))
            val result = if (modern) registration else
                WarpAccountValidation.result(request("PATCH", "reg/$id", JSONObject().put("warp_enabled", true), token))
            val config = WarpAccountValidation.objectField(result, "config")
            val peerObject = requireNotNull(config.optJSONArray("peers")?.optJSONObject(0)) {
                "Missing or invalid WARP peer"
            }
            val peer = WarpAccountValidation.peerKey(WarpAccountValidation.stringField(peerObject, "public_key"), key)
            val addresses = WarpAccountValidation.objectField(WarpAccountValidation.objectField(config, "interface"), "addresses")
            val ipv4 = WarpAccountValidation.ipv4(WarpAccountValidation.stringField(addresses, "v4"))
            val ipv6 = WarpAccountValidation.ipv6(WarpAccountValidation.stringField(addresses, "v6"))
            return WarpAccount(Base64.toBase64String(secret), peer, ipv4, ipv6)
        } finally {
            secret.fill(0)
        }
    }
}
