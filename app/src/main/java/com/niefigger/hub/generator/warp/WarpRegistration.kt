package com.niefigger.hub.generator.warp

import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import java.security.SecureRandom
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal object WarpRegistration {
    // Do not use a data class: its generated toString would expose the private key.
    class Account(val privateKey: String, val peerPublicKey: String,
                  val ipv4: String, val ipv6: String)

    fun register(request: (String, String, JSONObject?, String?) -> JSONObject): Account {
        val key = X25519PrivateKeyParameters(SecureRandom())
        val secret = key.encoded
        try {
            val pub = Base64.toBase64String(key.generatePublicKey().encoded)
            val tos = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())
            val registration = WarpAccountValidation.result(request("POST", "reg", JSONObject()
                .put("install_id", "").put("tos", tos).put("key", pub)
                .put("fcm_token", "").put("type", "ios").put("locale", "en_US"), null))
            val id = WarpAccountValidation.id(WarpAccountValidation.stringField(registration, "id"))
            val token = WarpAccountValidation.token(WarpAccountValidation.stringField(registration, "token"))
            val result = WarpAccountValidation.result(request("PATCH", "reg/$id", JSONObject().put("warp_enabled", true), token))
            val config = WarpAccountValidation.objectField(result, "config")
            val peerObject = requireNotNull(config.optJSONArray("peers")?.optJSONObject(0)) {
                "Missing or invalid WARP peer"
            }
            val peer = WarpAccountValidation.peerKey(WarpAccountValidation.stringField(peerObject, "public_key"), key)
            val addresses = WarpAccountValidation.objectField(WarpAccountValidation.objectField(config, "interface"), "addresses")
            val ipv4 = WarpAccountValidation.ipv4(WarpAccountValidation.stringField(addresses, "v4"))
            val ipv6 = WarpAccountValidation.ipv6(WarpAccountValidation.stringField(addresses, "v6"))
            return Account(Base64.toBase64String(secret), peer, ipv4, ipv6)
        } finally {
            secret.fill(0)
        }
    }
}
