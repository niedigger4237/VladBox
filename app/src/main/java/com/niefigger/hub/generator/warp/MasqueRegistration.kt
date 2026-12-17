package com.niefigger.hub.generator.warp

import org.json.JSONObject

/** Registered credentials are independent of the selected HTTP transport. */
internal class MasqueAccount(
    val privateKeyDer: String,
    val serverPublicKeyDer: String,
    val ipv4: String,
    val ipv6: String,
    val server: String,
    val port: Int,
    val deviceId: String,
    val token: String
) {
    companion object {
        const val DEFAULT_PORT = 443

        fun validated(privateKeyDer: String, serverPublicKeyDer: String,
                      ipv4: String, ipv6: String, server: String, port: Int,
                      deviceId: String, token: String): MasqueAccount {
            require(ipv4.isNotEmpty() || ipv6.isNotEmpty()) { "Missing MASQUE interface address" }
            require(port in 1..65535) { "Invalid MASQUE endpoint port" }
            require(!server.contains('/')) { "Invalid MASQUE endpoint" }
            return MasqueAccount(MasqueKeys.validatePrivateKey(privateKeyDer),
                MasqueKeys.normalizePublicKey(serverPublicKeyDer),
                ipv4.takeIf { it.isNotEmpty() }?.let(WarpAccountValidation::ipv4) ?: "",
                ipv6.takeIf { it.isNotEmpty() }?.let(WarpAccountValidation::ipv6) ?: "",
                WarpAccountValidation.ipv4(server), port,
                WarpAccountValidation.id(deviceId), WarpAccountValidation.token(token))
        }
    }
}

/** Enroll exactly one new device; never switch hosts after POST. */
internal object MasqueRegistration {
    fun register(request: (String, String, JSONObject?, String?) -> JSONObject): MasqueAccount {
        val keys = MasqueKeys.generate()
        val registration = WarpRegistration.modernResult(request("POST", "reg",
            WarpRegistration.modernPayload(), null))
        val id = WarpAccountValidation.id(WarpAccountValidation.stringField(registration, "id"))
        val token = WarpAccountValidation.token(WarpAccountValidation.stringField(registration, "token"))
        val enrolled = WarpRegistration.modernResult(request("PATCH", "reg/$id",
            JSONObject().put("key", keys.publicKeyDer).put("key_type", "secp256r1")
                .put("tunnel_type", "masque"), token))
        // The device's warp_enabled flag is not an enrollment success criterion
        // for MASQUE. A successful enroll may return false. Validate the returned
        // P-256 peer, addresses and endpoint instead, without another API mutation.
        val config = WarpAccountValidation.objectField(enrolled, "config")
        val peer = requireNotNull(config.optJSONArray("peers")?.optJSONObject(0)) {
            "Missing MASQUE server peer"
        }
        val addresses = WarpAccountValidation.objectField(
            WarpAccountValidation.objectField(config, "interface"), "addresses")
        // The public key is bound to the returned edge. Never guess an IP:
        // another Cloudflare address may present a different certificate.
        val endpoint = WarpAccountValidation.objectField(peer, "endpoint")
        val server = WarpAccountValidation.stringField(endpoint, "v4").removeSuffix(":0")
        require(server.isNotBlank()) { "Missing MASQUE endpoint address" }
        val ports = endpoint.optJSONArray("ports")
        val port = if (ports == null || ports.length() == 0) MasqueAccount.DEFAULT_PORT else {
            val value = ports.opt(0)
            require(value is Number && value.toDouble() == value.toInt().toDouble()) {
                "Invalid MASQUE endpoint port"
            }
            if (value.toInt() == 0) MasqueAccount.DEFAULT_PORT else value.toInt()
        }
        return MasqueAccount.validated(keys.privateKeyDer,
            WarpAccountValidation.stringField(peer, "public_key"),
            optionalAddress(addresses, "v4"), optionalAddress(addresses, "v6"),
            server, port, id, token)
    }

    private fun optionalAddress(json: JSONObject, name: String): String =
        if (!json.has(name) || json.isNull(name)) "" else WarpAccountValidation.stringField(json, name)
}
