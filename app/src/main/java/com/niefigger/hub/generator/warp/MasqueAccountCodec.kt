package com.niefigger.hub.generator.warp

import org.json.JSONObject

/** Separate versioned payload; never store in the WireGuard cache slot. */
internal object MasqueAccountCodec {
    fun encode(account: MasqueAccount): ByteArray = JSONObject()
        .put("version", 1).put("kind", "masque")
        .put("private", account.privateKeyDer).put("peer", account.serverPublicKeyDer)
        .put("v4", account.ipv4).put("v6", account.ipv6)
        .put("server", account.server).put("port", account.port)
        .put("id", account.deviceId).put("token", account.token)
        .toString().toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): MasqueAccount {
        try {
            require(bytes.size in 1..WarpAccountCodec.MAX_ENCRYPTED_SIZE)
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            require(json.getInt("version") == 1 && json.getString("kind") == "masque")
            return MasqueAccount.validated(json.getString("private"), json.getString("peer"),
                json.getString("v4"), json.getString("v6"), json.getString("server"),
                json.getInt("port"), json.getString("id"), json.getString("token"))
        } catch (_: Exception) {
            throw IllegalStateException("Saved MASQUE account is invalid")
        }
    }
}
