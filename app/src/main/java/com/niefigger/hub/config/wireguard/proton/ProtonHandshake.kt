package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.config.wireguard.proton.HandshakeIssue.Companion.checked
import org.json.JSONObject

/** Closed profile schema. No permanent detour, independent DNS route or fallback exit. */
internal object ProtonHandshake {
    const val KEY = "nf_handshake_detour"

    private fun ipv4(value: String): List<Int> {
        require(':' !in ProtonNetwork.dns(value))
        return value.split('.').map { it.toInt() }.also {
            require(it.size == 4 && it[0] in 1..223 && it[0] != 127 &&
                !(it[0] == 169 && it[1] == 254)) { "HD3 requires numeric unicast IPv4" }
        }
    }

    private fun internalDns(value: String): Boolean = runCatching {
        val ip = ipv4(value)
        ip[0] == 10 || (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 192 && ip[1] == 168)
    }.getOrDefault(false)

    private fun checkPeer(inner: JSONObject): List<String> = checked(Code.HD_PEER) {
        val addresses = inner.getJSONArray("address")
        val hosts = (0 until addresses.length()).map { addresses.getString(it).substringBefore('/') }
        require(hosts.any { ':' !in it && runCatching { ipv4(it) }.isSuccess })
        val peers = inner.getJSONArray("peers")
        require(peers.length() == 1)
        val peer = peers.getJSONObject(0)
        ipv4(ProtonMasqueChain.requireNumericPeer(inner))
        val allowed = peer.getJSONArray("allowed_ips")
        require(peer.getInt("port") in 1..65535 && !peer.has("reserved") &&
            (0 until allowed.length()).any { allowed.getString(it) == "0.0.0.0/0" })
        hosts
    }

    fun dnsChoices(proton: ProtonNativeExporter.Output): List<String> {
        val inner = checked(Code.HD_STRUCTURE) { JSONObject(proton.endpointJson) }
        checked(Code.HD_TRANSPORT) {
            require(inner.optString("transport", "udp") in setOf("", "udp") && !inner.has("amnezia"))
        }
        val hosts = checkPeer(inner)
        checked(Code.HD_STRUCTURE) { ProtonMasqueChain.validateInner(proton) }
        return proton.sourceDns.distinct().filter { it !in hosts && internalDns(it) }
            .ifEmpty { throw HandshakeIssue(Code.HD_DNS) }
    }

    // Project only the DNS list. Keep both address families, routes, MTU and peer settings intact.
    fun checkSource(proton: ProtonNativeExporter.Output, selected: String? = null): ProtonNativeExporter.Output {
        val choices = dnsChoices(proton)
        val dns = selected ?: choices.singleOrNull() ?: throw HandshakeIssue(Code.HD_DNS)
        if (dns !in choices) throw HandshakeIssue(Code.HD_DNS)
        return proton.copy(sourceDns = listOf(dns))
    }

    fun prepare(pair: ProtonMasqueChain.Prepared): ProtonMasqueChain.Prepared {
        val root = JSONObject(pair.chainJson)
        val inner = root.getJSONArray("endpoints").getJSONObject(0)
        require(inner.remove("detour") == ProtonMasqueChain.OUTER)
        val dns = root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("server")
        inner.put(KEY, JSONObject().put("helper", ProtonMasqueChain.OUTER).put("probe_dns", dns)
            .put("timeout", "15s").put("on_failure", "stop"))
        val outer = root.getJSONArray("outbounds").getJSONObject(0)
        outer.put("nf_managed_client", true).put("nf_idle_suspend", "1s").put("nf_idle_teardown", "1s")
        validate(root, inner, outer)
        return ProtonMasqueChain.Prepared(pair.outerJson, root.toString(2))
    }

    fun validate(root: JSONObject, inner: JSONObject, outer: JSONObject) {
        require(inner.keys().asSequence().all { it in setOf("tag", "type", "address", "private_key",
            "mtu", "peers", "transport", KEY) })
        val hosts = checkPeer(inner)
        val probe = checked(Code.HD_DNS) {
            val dns = root.getJSONObject("dns")
            ProtonChainDns.validate(dns)
            val servers = dns.getJSONArray("servers")
            require(servers.length() == 1)
            servers.getJSONObject(0).getString("server").also { require(it !in hosts && internalDns(it)) }
        }
        val hd = inner.getJSONObject(KEY)
        require(hd.length() == 4 && hd.opt("helper") == ProtonMasqueChain.OUTER &&
            hd.opt("probe_dns") == probe && hd.opt("timeout") == "15s" && hd.opt("on_failure") == "stop")
        checked(Code.HD_TRANSPORT) { validateTransport(inner, outer) }
    }

    private fun validateTransport(inner: JSONObject, outer: JSONObject) {
        require(inner.optString("transport", "udp") in setOf("", "udp"))
        require(outer.keys().asSequence().all { it in setOf("type", "tag", "system", "use_http2",
            "address", "port", "credentials", "tls", "nf_managed_client", "nf_idle_suspend", "nf_idle_teardown") })
        require(outer.opt("type") == "masque" && outer.opt("use_http2") is Boolean &&
            outer.opt("nf_managed_client") == true && outer.opt("nf_idle_suspend") == "1s" &&
            outer.opt("nf_idle_teardown") == "1s" && outer.getJSONObject("credentials").has("ipv4"))
        ipv4(outer.getString("address"))
        val tls = outer.getJSONObject("tls")
        require(tls.length() == 2 && tls.opt("insecure") == false && tls.getString("server_name").isNotBlank())
    }
}
