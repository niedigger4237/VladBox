package com.niefigger.hub.generator.warp

import org.json.JSONObject
import com.niefigger.hub.generator.warp.MasqueRegistrationTrace.Phase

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
    fun register(request: (String, String, JSONObject?, String?) -> JSONObject): MasqueAccount =
        register(null, request)

    fun register(trace: MasqueRegistrationTrace?,
                 request: (String, String, JSONObject?, String?) -> JSONObject): MasqueAccount {
        trace?.phase = Phase.KEY_GENERATION
        val keys = MasqueKeys.generate()
        fun result(response: JSONObject): JSONObject {
            trace?.phase = Phase.RESULT
            return WarpRegistration.modernResult(response)
        }
        val registration = result(request("POST", "reg", WarpRegistration.modernPayload(), null))
        trace?.phase = Phase.CREDENTIALS
        val id = WarpAccountValidation.id(WarpAccountValidation.stringField(registration, "id"))
        val token = WarpAccountValidation.token(WarpAccountValidation.stringField(registration, "token"))
        val enrolled = result(request("PATCH", "reg/$id",
            JSONObject().put("key", keys.publicKeyDer).put("key_type", "secp256r1")
                .put("tunnel_type", "masque"), token))
        // The device's warp_enabled flag is not an enrollment success criterion
        // for MASQUE. A successful enroll may return false. Validate the returned
        // P-256 peer, addresses and endpoint instead, without another API mutation.
        trace?.phase = Phase.CONFIG
        val config = WarpAccountValidation.objectField(enrolled, "config")
        trace?.phase = Phase.PEER
        val peer = requireNotNull(config.optJSONArray("peers")?.optJSONObject(0)) {
            "Missing MASQUE server peer"
        }
        trace?.phase = Phase.ADDRESSES
        val addresses = WarpAccountValidation.objectField(
            WarpAccountValidation.objectField(config, "interface"), "addresses")
        val ipv4 = optionalAddress(addresses, "v4")
        val ipv6 = optionalAddress(addresses, "v6")
        require(ipv4.isNotEmpty() || ipv6.isNotEmpty()) { "Missing MASQUE interface address" }
        if (ipv4.isNotEmpty()) WarpAccountValidation.ipv4(ipv4)
        if (ipv6.isNotEmpty()) WarpAccountValidation.ipv6(ipv6)
        trace?.phase = Phase.ENDPOINT
        // The public key is bound to the returned edge. Never guess an IP:
        // another Cloudflare address may present a different certificate.
        val endpoint = WarpAccountValidation.objectField(peer, "endpoint")
        val raw = WarpAccountValidation.stringField(endpoint, "v4")
        val server = raw.substringBefore(':')
        require('/' !in server)
        WarpAccountValidation.ipv4(server)
        // The API may encode the port inline. :0 is a placeholder. Do not
        // guess which edge to use when two explicit values disagree.
        val inline = if (':' !in raw) 0 else raw.substringAfter(':').let {
            require(it.matches(Regex("[0-9]{1,5}")))
            it.toInt().also { port -> require(port in 0..65535) }
        }
        val ports = endpoint.optJSONArray("ports")
        require(!endpoint.has("ports") || endpoint.isNull("ports") || ports != null)
        val listed = if (ports == null || ports.length() == 0) 0 else {
            val value = ports.opt(0)
            require(value is Number && value.toDouble() == value.toInt().toDouble() &&
                value.toInt() in 0..65535) { "Invalid MASQUE endpoint port" }
            value.toInt()
        }
        require(inline == 0 || listed == 0 || inline == listed) { "Conflicting MASQUE endpoint ports" }
        val port = inline.takeIf { it != 0 } ?: listed.takeIf { it != 0 } ?: MasqueAccount.DEFAULT_PORT
        trace?.phase = Phase.PUBLIC_KEY
        return MasqueAccount.validated(keys.privateKeyDer,
            WarpAccountValidation.stringField(peer, "public_key"), ipv4, ipv6, server, port, id, token)
    }

    private fun optionalAddress(json: JSONObject, name: String): String =
        if (!json.has(name) || json.isNull(name)) "" else WarpAccountValidation.stringField(json, name)
}
