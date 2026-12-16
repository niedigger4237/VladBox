package com.niefigger.hub.config.wireguard.proton

import org.json.JSONArray
import org.json.JSONObject

/** Native NF Core export. Source credentials are never included in diagnostics.
 * DNS is a configuration-level setting, not a WireGuard endpoint field.
 */
internal object ProtonNativeExporter {
    data class Output(val endpointJson: String, val sourceDns: List<String>) {
        override fun toString() = "ProtonNativeOutput(redacted)"

        /** Config fragment for explicit integration, not a complete runnable configuration.
         * Keep all source DNS addresses in order. The first is the configured default;
         * this does not implement multi-server DNS failover.
         */
        fun configFragment(): String {
            val endpoint = JSONObject(endpointJson)
            val fragment = JSONObject().put("endpoints", JSONArray().put(endpoint))
            if (sourceDns.isNotEmpty()) {
                val servers = JSONArray()
                sourceDns.forEachIndexed { index, address ->
                    servers.put(JSONObject()
                        .put("type", "udp")
                        .put("tag", "proton-dns-${index + 1}")
                        .put("server", address)
                        .put("server_port", 53)
                        .put("detour", endpoint.getString("tag")))
                }
                fragment.put("dns", JSONObject().put("servers", servers).put("final", "proton-dns-1"))
            }
            return fragment.toString(2)
        }
    }

    fun export(config: ProtonParser.Config, records: List<ProtonEndpointCatalog.Record>,
               transport: ProtonEndpointCatalog.Transport,
               globalPorts: List<Int> = emptyList(), selectedPort: Int? = null): Output {
        // This exporter is for plain WireGuard profiles; do not silently strip AWG options.
        require(config.awg.isEmpty()) { "Native Proton export requires a plain WireGuard profile" }
        val resolution = ProtonEndpointCatalog.resolve(records, config.host, config.publicKey,
            transport, globalPorts, selectedPort)
        require(resolution.state == ProtonEndpointCatalog.State.MATCH) {
            "Proton catalog resolution: ${resolution.state.name}"
        }
        val host = requireNotNull(resolution.host)
        require(host != "0.0.0.0") { "Invalid Proton endpoint address" }
        val port = requireNotNull(resolution.port)
        require(port in 1..65535)
        val peer = JSONObject()
            .put("address", host)
            .put("port", port)
            .put("public_key", config.publicKey)
            .put("allowed_ips", JSONArray(config.allowedIps))
            .put("persistent_keepalive_interval", config.keepalive ?: 0)
        config.presharedKey?.let { peer.put("pre_shared_key", it) }
        val tag = config.name.filterNot { it.isISOControl() }.take(128).ifBlank { "Proton" }
        val endpoint = JSONObject()
            .put("type", "wireguard")
            .put("tag", tag)
            .put("address", JSONArray(config.addresses))
            .put("private_key", config.privateKey)
            .put("mtu", config.mtu ?: 1408)
            .put("peers", JSONArray().put(peer))
        when (transport) {
            ProtonEndpointCatalog.Transport.UDP -> Unit
            ProtonEndpointCatalog.Transport.TCP -> endpoint.put("transport", "proton_tcp")
            ProtonEndpointCatalog.Transport.STEALTH -> endpoint
                .put("transport", "proton_stealth")
                .put("proton_stealth_server_name", "auto")
        }
        return Output(endpoint.toString(2), config.dns.toList())
    }
}
