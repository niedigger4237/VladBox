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


    val s13Strategies = listOf("baseline", "fake_once", "l1_only", "junk_only", "hybrid", "hybrid_full", "fake_junk", "l1_junk", "adaptive")

    data class HybridSettings(val domain: String = "example.com", val jc: Int = 3, val jmin: Int = 32, val jmax: Int = 128)

    fun hasL1(strategy: String) = strategy in setOf("l1_only", "hybrid", "hybrid_full", "l1_junk", "adaptive")
    fun hasJunk(strategy: String) = strategy in setOf("junk_only", "hybrid_full", "fake_junk", "l1_junk", "adaptive")

    fun hybridOptions(strategy: String, settings: HybridSettings): JSONObject {
        require(strategy in s13Strategies) { "Invalid S13 strategy" }
        val node = JSONObject().put("strategy", strategy).put("adaptive", strategy == "adaptive")
        if (hasL1(strategy)) {
            val domain = settings.domain.removeSuffix(".")
            require(domain.length in 1..253 && domain.split('.').all {
                it.length in 1..63 && it.matches(Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?"))
            } && !domain.matches(Regex("[0-9.]+"))) { "Invalid L1 domain" }
            node.put("l1_domain", domain)
        }
        if (hasJunk(strategy)) {
            require(settings.jc in 1..16 && settings.jmin in 1..1200 && settings.jmax in settings.jmin..1200) {
                "Jc 1–16; 1 ≤ Jmin ≤ Jmax ≤ 1200"
            }
            node.put("jc", settings.jc).put("jmin", settings.jmin).put("jmax", settings.jmax)
        }
        return node
    }

    fun diagnostic(output: Output, strategy: String, settings: HybridSettings = HybridSettings()): Output {
        val hybrid = hybridOptions(strategy, settings)
        val node = JSONObject(output.endpointJson)
        require(node.opt("type") == "wireguard" && !node.has("transport") && !node.has("detour") &&
            !node.has("byedpi") && !node.has("amnezia") && !node.has("listen_port") &&
            node.getJSONArray("peers").length() == 1) { "S13 requires one plain UDP peer" }
        val peer = node.getJSONArray("peers").getJSONObject(0)
        val port = peer.opt("port") as? Number ?: throw IllegalArgumentException("Invalid S13 port")
        require(port.toDouble() == port.toInt().toDouble() && port.toInt() in 1..65535 && !peer.has("reserved")) {
            "S13 requires a valid port without reserved bytes"
        }
        val host = peer.getString("address")
        require(host.matches(Regex("[0-9a-fA-F:.]+")) && (':' in host ||
            (host.split('.').size == 4 && host.split('.').all { (it.toIntOrNull() ?: -1) in 0..255 && it.toInt().toString() == it }))) { "S13 requires a numeric IP" }
        val ip = try { java.net.InetAddress.getByName(host) } catch (_: java.net.UnknownHostException) { throw IllegalArgumentException("Invalid S13 IP") }
        require(!ip.isMulticastAddress && !ip.isAnyLocalAddress)
        node.put("transport", "proton_udp_byedpi")
            .put("byedpi", hybrid)
        return output.copy(endpointJson = node.toString(2))
    }

    fun convert(sources: List<ProtonParser.Source>, records: List<ProtonEndpointCatalog.Record>,
                transport: ProtonEndpointCatalog.Transport, selectedPort: Int? = null,
                checkCancelled: () -> Unit = {}): ProtonStructuredExporter.Batch =
        convertS13(sources, records, transport, selectedPort, null, checkCancelled = checkCancelled)

    fun convertS13(sources: List<ProtonParser.Source>, records: List<ProtonEndpointCatalog.Record>,
                   transport: ProtonEndpointCatalog.Transport, selectedPort: Int?, strategy: String?, settings: HybridSettings = HybridSettings(),
                   checkCancelled: () -> Unit): ProtonStructuredExporter.Batch {
        require(strategy == null || transport == ProtonEndpointCatalog.Transport.UDP)
        require(sources.size <= ProtonImport.MAX_FILES) { "Too many configurations" }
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
                val output = if (strategy == null) {
                    export(config, records, transport, selectedPort = selectedPort)
                } else {
                    // S13 compares the original UDP peer, independent of any loaded catalog.
                    diagnostic(render(config, transport, config.host, selectedPort ?: config.port), strategy, settings)
                }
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
               globalPorts: List<Int> = emptyList(), selectedPort: Int? = null): Output {
        // This exporter is for plain WireGuard profiles; do not silently strip AWG options.
        require(config.awg.isEmpty()) { "Native Proton export requires a plain WireGuard profile" }
        val resolution = ProtonEndpointCatalog.resolve(records, config.host, config.publicKey,
            transport, globalPorts, selectedPort)
        require(resolution.state == ProtonEndpointCatalog.State.MATCH) {
            "Proton catalog resolution: ${resolution.state.name}"
        }
        return render(config, transport, requireNotNull(resolution.host), requireNotNull(resolution.port))
    }

    /** The inner hop remains the original plain WireGuard transport. A catalog
     * is optional for this chain; a supplied catalog must match the profile. */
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
                       host: String, port: Int): Output {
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
            ProtonEndpointCatalog.Transport.STEALTH -> endpoint
                .put("transport", "proton_stealth")
                .put("proton_stealth_server_name", "auto")
        }
        return Output(endpoint.toString(2), config.dns.toList())
    }
}
