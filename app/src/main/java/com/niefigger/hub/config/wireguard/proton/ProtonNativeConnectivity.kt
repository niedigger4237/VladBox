package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.bg.proto.TestInstance
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.config.ConfigBean
import java.net.URI
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.fmt.wireguard.WireGuardConf
import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Ephemeral test instance: no database writes, no running VPN replacement. */
internal object ProtonNativeConnectivity {
    /** Build the probe from the exported INI through Hub's actual AWG importer and
     * endpoint builder. No rewriting of manual I2-I5 or advanced options. */
    fun standaloneWarpConfig(output: WarpConfExporter.Output): String {
        val source = ProtonParser.parse(ProtonParser.Source(output.fileName, output.text))
        val imported = WireGuardConf.parseWithWarnings(output.text)
        require(imported.warnings.all { it == "DNS from file was not applied; global DNS is unchanged." }) {
            "Unsupported WARP probe configuration"
        }
        val bean = imported.bean
        require(bean.isAmnezia && !bean.system && bean.wgListenPort == 0 &&
            JSONArray(bean.wgExtraPeers.ifBlank { "[]" }).length() == 0 &&
            bean.wgDialer.isBlank() && bean.wgTransport in setOf("", "udp"))
        require("0.0.0.0/0" in source.allowedIps && "::/0" in source.allowedIps) {
            "Standalone WARP probe requires full dual-stack routing"
        }
        val endpoint = JSONObject(buildSingBoxEndpointWireguardBean(bean).asMap())
            .put("tag", ProtonMasqueChain.EXIT)
        ProtonMasqueChain.requireNumericPeer(endpoint)
        val fragment = JSONObject().put("endpoints", JSONArray().put(endpoint))
            .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT))
        if (source.dns.isNotEmpty()) {
            val servers = JSONArray()
            source.dns.forEachIndexed { index, address ->
                servers.put(JSONObject().put("type", "udp").put("tag", "warp-dns-$index")
                    .put("server", address).put("server_port", 53).put("detour", ProtonMasqueChain.EXIT))
            }
            fragment.put("dns", JSONObject().put("servers", servers).put("final", "warp-dns-0"))
        }
        return ProtonWarpProbe.config(fragment.toString(), ProtonWarpProbe.Stage.WARP)
    }

    suspend fun probeWarp(output: WarpConfExporter.Output): Int {
        currentCoroutineContext().ensureActive()
        val latency = probeStandalone(standaloneWarpConfig(output))
        currentCoroutineContext().ensureActive()
        require(latency > 0) { "WARP connectivity probe failed" }
        return latency
    }

    // The global URL test preference may be HTTP, which is invalid for
    // this HTTPS-only probe. Keep the standalone generator independent.
    suspend fun probeStandalone(config: String): Int = probe(config, com.niefigger.hub.CONNECTION_TEST_URL)

    suspend fun probe(config: String): Int = probe(config, DataStore.connectionTestURL)

    // Use a fixed HTTPS hostname (never an IP literal or user-supplied URL).
    // Type 0 passes this graph verbatim through buildConfig, including DNS detour.
    suspend fun probeMasque(config: String): Int {
        val root = JSONObject(config)
        require(root.getJSONObject("log").getBoolean("disabled"))
        root.remove("log")
        val nodes = root.getJSONArray("outbounds")
        require(nodes.length() == 1 && nodes.getJSONObject(0).getString("type") == "masque")
        val checked = ProtonWarpProbe.config(root.toString(), ProtonWarpProbe.Stage.WARP)
        return probe(checked, "https://www.gstatic.com/generate_204")
    }

    private suspend fun probe(config: String, url: String): Int {
        val uri = URI(url)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() && uri.userInfo == null)
        val bean = ConfigBean().apply {
            initializeDefaultValues()
            type = 0
            name = "WARP connectivity probe"
            this.config = config
        }
        var phase = TestInstance.Phase.CONFIG
        return try {
            TestInstance(ProxyEntity().putBean(bean), url, 10000).doTest { phase = it }
        } catch (e: com.niefigger.hub.generator.warp.MasqueFailure) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val code = when (phase) {
                TestInstance.Phase.CONFIG -> ProtonDiagnostics.Code.CORE_CREATE
                TestInstance.Phase.START -> ProtonDiagnostics.Code.CORE_START
                TestInstance.Phase.EXCHANGE -> {
                    if (ProtonDiagnostics.classify(e) != ProtonDiagnostics.Code.UNKNOWN) throw e
                    ProtonDiagnostics.Code.NATIVE_FAILURE
                }
            }
            throw ProtonDiagnostics.NativeFailure(code)
        }
    }
}
