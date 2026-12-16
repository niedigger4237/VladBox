package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject

/** Platform implementations must encrypt at rest and replace atomically. */
internal interface WarpAccountStore {
    fun exists(): Boolean
    fun load(): WarpAccount?
    fun save(account: WarpAccount)
    fun clear()
}

/** Versioned payload inside the platform encryption envelope. Never log it. */
internal object WarpAccountCodec {
    const val MAX_ENCRYPTED_SIZE = 16 * 1024

    fun encode(account: WarpAccount): ByteArray = JSONObject()
        .put("version", 1).put("kind", "wireguard")
        .put("private", account.privateKey).put("peer", account.peerPublicKey)
        .put("v4", account.ipv4).put("v6", account.ipv6)
        .toString().toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): WarpAccount {
        try {
            require(bytes.size in 1..MAX_ENCRYPTED_SIZE)
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            require(json.getInt("version") == 1 && json.getString("kind") == "wireguard")
            val privateKey = json.getString("private")
            require(privateKey.matches(Regex("[A-Za-z0-9+/]{43}=")))
            val raw = Base64.decode(privateKey)
            try {
                require(raw.size == 32 && Base64.toBase64String(raw) == privateKey &&
                    raw.any { it.toInt() != 0 })
                val key = X25519PrivateKeyParameters(raw, 0)
                val peer = WarpAccountValidation.peerKey(json.getString("peer"), key)
                return WarpAccount(privateKey, peer,
                    WarpAccountValidation.ipv4(json.getString("v4")),
                    WarpAccountValidation.ipv6(json.getString("v6")))
            } finally {
                raw.fill(0)
            }
        } catch (_: Exception) {
            // JSON and cryptography exceptions may include input.
            throw IllegalStateException("Saved WARP account is invalid")
        }
    }
}
