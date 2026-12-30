package com.niefigger.hub.config.wireguard.proton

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

    private fun checkPeer(inner: JSONObject, dns: String) {
        val ip = ipv4(dns)
        require(ip[0] == 10 || (ip[0] == 172 && ip[1] in 16..31) ||
            (ip[0] == 192 && ip[1] == 168)) { "HD3 requires internal Proton DNS" }
        val addresses = inner.getJSONArray("address")
        val hosts = (0 until addresses.length()).map { addresses.getString(it).substringBefore('/') }
        require(dns !in hosts && hosts.any { ':' !in it })
        val peer = inner.getJSONArray("peers").getJSONObject(0)
        ipv4(ProtonMasqueChain.requireNumericPeer(inner))
        val allowed = peer.getJSONArray("allowed_ips")
        require(!peer.has("reserved") && (0 until allowed.length()).any { allowed.getString(it) == "0.0.0.0/0" }) {
            "HD3 requires full IPv4 routing via Proton"
        }
    }

    fun checkSource(proton: ProtonNativeExporter.Output) {
        require(proton.sourceDns.size == 1) { "HD3 requires one internal Proton DNS server" }
        checkPeer(ProtonMasqueChain.validateInner(proton), proton.sourceDns.single())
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
        val dns = root.getJSONObject("dns")
        ProtonChainDns.validate(dns)
        val servers = dns.getJSONArray("servers")
        require(servers.length() == 1)
        val probe = servers.getJSONObject(0).getString("server")
        checkPeer(inner, probe)
        val hd = inner.getJSONObject(KEY)
        require(hd.length() == 4 && hd.opt("helper") == ProtonMasqueChain.OUTER &&
            hd.opt("probe_dns") == probe && hd.opt("timeout") == "15s" && hd.opt("on_failure") == "stop")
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
