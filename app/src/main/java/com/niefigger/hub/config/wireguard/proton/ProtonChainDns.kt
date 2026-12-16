package com.niefigger.hub.config.wireguard.proton

import org.json.JSONObject

/** DNS for portable generated chains and isolated connectivity probes.
 * Managed runtime DNS is intentionally governed by Hub's routing profile.
 * Numeric DNS addresses avoid a recursive bootstrap lookup through the chain.
 */
internal object ProtonChainDns {
    fun validate(dns: JSONObject) {
        require(dns.keys().asSequence().toSet() == setOf("servers", "final")) { "Invalid chain DNS options" }
        val servers = dns.getJSONArray("servers")
        require(servers.length() > 0) { "Missing chain DNS server" }
        val tags = mutableSetOf<String>()
        for (i in 0 until servers.length()) {
            val server = servers.getJSONObject(i)
            require(server.keys().asSequence().toSet() == setOf("type", "tag", "server", "server_port", "detour")) {
                "Unsupported chain DNS options"
            }
            require(server.opt("type") == "udp" && server.opt("detour") == ProtonMasqueChain.EXIT) {
                "Chain DNS must use the exit"
            }
            val port = server.opt("server_port")
            require(port is Number && port.toDouble() == 53.0) { "Invalid chain DNS port" }
            val tag = server.opt("tag") as? String ?: throw IllegalArgumentException("Invalid chain DNS tag")
            require(tag.isNotBlank() && tags.add(tag)) { "Invalid or duplicate chain DNS tag" }
            val address = server.opt("server") as? String ?: throw IllegalArgumentException("Invalid chain DNS address")
            ProtonNetwork.dns(address)
        }
        require(dns.opt("final") in tags) { "Unknown final chain DNS server" }
    }
}
