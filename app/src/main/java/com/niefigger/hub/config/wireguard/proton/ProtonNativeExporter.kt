package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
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

    /** Explicit numeric TCP destination; no DNS lookup or implicit UDP fallback. */
    fun manualTcpAddress(host: String): String {
        val address = host.trim().removeSurrounding("[", "]")
        require(address.length in 1..45) { "Invalid TCP endpoint IP" }
        ProtonNetwork.dns(address)
        require(address != "0.0.0.0" && !address.all { it == '0' || it == ':' }) { "Invalid TCP endpoint IP" }
        return address
    }

    fun validManualTcpEndpoint(host: String, port: Int?): Boolean =
        port != null && port in 1..65535 && runCatching { manualTcpAddress(host) }.isSuccess

    fun convert(sources: List<ProtonParser.Source>, records: List<ProtonEndpointCatalog.Record>,
                transport: ProtonEndpointCatalog.Transport, selectedPort: Int? = null,
                manualHost: String? = null, tcpStrategy: String = "", checkCancelled: () -> Unit = {}): ProtonStructuredExporter.Batch {
        require(sources.size <= ProtonImport.MAX_FILES) { "Too many configurations" }
        if (transport == ProtonEndpointCatalog.Transport.TCP_BYEDPI && records.isEmpty()) {
            require(sources.size == 1) { "Manual TCP endpoint requires exactly one configuration" }
        }
        val outputs = mutableListOf<ProtonConfExporter.Output>()
        val errors = mutableListOf<String>()
        val seen = mutableSetOf<ProtonParser.Config>()
        var remaining = ProtonImport.MAX_BATCH_BYTES
        sources.forEachIndexed { index, source ->
            checkCancelled()
            try {
                val size = ProtonImport.size(source.text)
                require(size <= remaining) { "Combined import exceeds limit" }
                remaining -= size
                val config = ProtonParser.parse(source)
                if (!seen.add(config.copy(name = ""))) {
                    errors += "Configuration ${index + 1}: duplicate (skipped)"
                    return@forEachIndexed
                }
                val output = export(config, records, transport, selectedPort = selectedPort, manualHost = manualHost, tcpStrategy = tcpStrategy)
                // Numeric prefix guarantees distinct safe filenames regardless of input names.
                outputs += ProtonConfExporter.Output("proton-native-${index + 1}.json", output.configFragment())
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                errors += "Configuration ${index + 1}: ${e.message ?: "Invalid configuration"}"
            }
        }
        checkCancelled()
        return ProtonStructuredExporter.Batch(outputs, errors)
    }

    fun export(config: ProtonParser.Config, records: List<ProtonEndpointCatalog.Record>,
               transport: ProtonEndpointCatalog.Transport,
               globalPorts: List<Int> = emptyList(), selectedPort: Int? = null, manualHost: String? = null, tcpStrategy: String = ""): Output {
        require(tcpStrategy in setOf("", "baseline", "split", "split_multi", "adaptive") &&
            (tcpStrategy.isEmpty() || transport == ProtonEndpointCatalog.Transport.TCP_BYEDPI)) { "Invalid Proton TCP strategy" }
        // This exporter is for plain WireGuard profiles; do not silently strip AWG options.
        require(config.awg.isEmpty()) { "Native Proton export requires a plain WireGuard profile" }
        if (transport == ProtonEndpointCatalog.Transport.TCP_BYEDPI && records.isEmpty()) {
            require(manualHost != null && validManualTcpEndpoint(manualHost, selectedPort)) { "Enter a valid TCP endpoint IP and port" }
            return render(config, transport, manualTcpAddress(manualHost), requireNotNull(selectedPort), tcpStrategy)
        }
        require(manualHost == null) { "Manual TCP endpoint is only supported for S14 without a catalog" }
        val resolution = ProtonEndpointCatalog.resolve(records, config.host, config.publicKey,
            transport, globalPorts, selectedPort)
        require(resolution.state == ProtonEndpointCatalog.State.MATCH) {
            "Proton catalog resolution: ${resolution.state.name}"
        }
        return render(config, transport, requireNotNull(resolution.host), requireNotNull(resolution.port), tcpStrategy)
    }

    /** The inner hop remains the original plain WireGuard transport. A catalog
     * is optional in this mode only; a supplied catalog is never silently ignored. */
    fun exportForWarpChain(config: ProtonParser.Config, records: List<ProtonEndpointCatalog.Record>,
                           selectedPort: Int? = null): Output {
        if (records.isEmpty()) {
            return render(config, ProtonEndpointCatalog.Transport.UDP, config.host, selectedPort ?: config.port)
        }
        val resolution = ProtonEndpointCatalog.resolve(records, config.host, config.publicKey,
            ProtonEndpointCatalog.Transport.UDP, selectedPort = selectedPort)
        val originalPort = if (selectedPort == null &&
            resolution.state == ProtonEndpointCatalog.State.PORT_REQUIRED &&
            resolution.host == config.host && resolution.ports.isEmpty()) config.port else selectedPort
        return export(config, records, ProtonEndpointCatalog.Transport.UDP, selectedPort = originalPort)
    }

    private fun render(config: ProtonParser.Config, transport: ProtonEndpointCatalog.Transport,
                       host: String, port: Int, tcpStrategy: String = ""): Output {
        require(config.awg.isEmpty()) { "Native Proton export requires a plain WireGuard profile" }
        require(host.isNotBlank() && host !in setOf("0.0.0.0", "::", "0:0:0:0:0:0:0:0")) { "Invalid Proton endpoint address" }
        require(port in 1..65535) { "Invalid Proton port" }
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
            ProtonEndpointCatalog.Transport.TCP_BYEDPI -> {
                endpoint.put("transport", "proton_tcp_byedpi")
                if (tcpStrategy.isNotEmpty()) endpoint.put("proton_tcp_byedpi_strategy", tcpStrategy)
            }
            ProtonEndpointCatalog.Transport.STEALTH -> endpoint
                .put("transport", "proton_stealth")
                .put("proton_stealth_server_name", "auto")
        }
        return Output(endpoint.toString(2), config.dns.toList())
    }
}
