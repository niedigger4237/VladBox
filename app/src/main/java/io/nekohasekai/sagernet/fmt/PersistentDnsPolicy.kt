package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.SagerNet
import java.io.File
import java.security.MessageDigest

/** Hash effective DNS and static egress configuration, never write credentials to metadata. */
internal object PersistentDnsPolicy {
    fun directory(): File = File(SagerNet.application.noBackupFilesDir, "nf-dns-cache-v1")

    private val staticTypes = setOf("direct", "socks", "http", "vless", "vmess", "trojan",
        "shadowsocks", "shadowtls", "hysteria", "hysteria2", "tuic", "wireguard", "ssh", "anytls")

    private fun canonical(value: JsonElement): JsonElement = when {
        value.isJsonObject -> JsonObject().apply {
            value.asJsonObject.entrySet().sortedBy { it.key }.forEach { add(it.key, canonical(it.value)) }
        }
        value.isJsonArray -> JsonArray().apply { value.asJsonArray.forEach { add(canonical(it)) } }
        else -> value
    }

    // A local rule-set may be replaced in place without changing its JSON path.
    // Fingerprint its bytes, not merely its name, size or modification time.
    // Remote rule-sets can change independently; keep those sessions in memory.
    private const val maxRuleSetBytes = 64L * 1024 * 1024

    private fun ruleSetFingerprints(root: JsonObject): JsonArray? {
        val result = JsonArray()
        val route = root.get("route") ?: return result
        if (!route.isJsonObject) return null
        val sets = route.asJsonObject.get("rule_set") ?: return result
        if (!sets.isJsonArray) return null
        var remaining = maxRuleSetBytes
        val buffer = ByteArray(32 * 1024)
        for (entry in sets.asJsonArray) {
            if (!entry.isJsonObject) return null
            val rule = entry.asJsonObject
            val type = rule.get("type")
            if (type != null && (!type.isJsonPrimitive || !type.asJsonPrimitive.isString)) return null
            when (type?.asString.orEmpty()) {
                "", "inline" -> continue // Inline bytes are already covered by the route JSON.
                "local" -> {
                    val path = rule.get("path")?.takeIf {
                        it.isJsonPrimitive && it.asJsonPrimitive.isString
                    }?.asString ?: return null
                    val file = File(path)
                    val fingerprint = try {
                        if (!file.isAbsolute || !file.isFile) return null
                        val size = file.length()
                        val modified = file.lastModified()
                        if (size <= 0 || size > remaining) return null
                        val digest = MessageDigest.getInstance("SHA-256")
                        var read = 0L
                        file.inputStream().use { stream ->
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                read += count
                                if (read > size || read > remaining) return null
                                digest.update(buffer, 0, count)
                            }
                        }
                        if (read != size || file.length() != size || file.lastModified() != modified) return null
                        remaining -= read
                        digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    } catch (_: java.io.IOException) {
                        return null
                    } catch (_: SecurityException) {
                        return null
                    }
                    result.add(JsonObject().apply {
                        addProperty("path", path)
                        addProperty("sha256", fingerprint)
                    })
                }
                else -> return null
            }
        }
        return result
    }

    /** Network context for an interactive VPN disk cache. The hash includes
     * boot identity, physical network handle, ordered DNS servers and Private
     * DNS state. Do not persist these values or log them. */
    data class NetworkScope(val bootCount: Int, val handle: Long, val interfaceName: String,
        val servers: List<String>, val privateDnsActive: Boolean, val privateDnsName: String?)

    fun vpnScope(config: String, proxyId: Long, routeProfile: String, generation: String,
                 network: NetworkScope?, networkResetEnabled: Boolean = true): String? {
        // Without the handover restart, the immutable disk scope could be
        // contaminated by answers from a different physical network.
        if (!networkResetEnabled) return null
        if (network == null || network.bootCount < 0 || network.handle == 0L ||
            network.interfaceName.isBlank() || network.servers.isEmpty()) return null
        return scope(config, proxyId, routeProfile, generation, network = network)
    }

    /** Autonomous boot uses memory, so a handover must not invalidate the
     * boot input revision through a write to the disk cache generation.
     * Manual cache clearing still changes the persisted generation. */
    fun invalidateRootScopeOnHandover(persistentRequested: Boolean, bootRequested: Boolean): Boolean =
        persistentRequested && !bootRequested

    /** Autonomous ROOT starts cannot recapture Android's network context.
     * Only admit a disk scope at an interactive start with known identity.
     * The standalone core still owns live network changes. */
    fun rootScope(config: String, proxyId: Long, routeProfile: String, generation: String,
                  network: NetworkScope?, autonomousRestart: Boolean): String? {
        if (autonomousRestart) return null
        return vpnScope(config, proxyId, routeProfile, generation, network)
    }

    fun scope(config: String, proxyId: Long, routeProfile: String, generation: String,
              autonomousRestart: Boolean = false, network: NetworkScope? = null): String? {
        val root = JsonParser.parseString(config).asJsonObject
        val experimental = root.get("experimental")
        if (experimental?.isJsonObject == true && experimental.asJsonObject.has("cache_file")) return null
        val dns = root.get("dns")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if (listOf("disable_cache", "disable_expire").any { dns.get(it)?.let { v -> v.isJsonPrimitive && v.asString == "true" } == true }) return null
        for (key in listOf("outbounds", "endpoints")) {
            val entries = root.get(key) ?: continue
            if (!entries.isJsonArray || entries.asJsonArray.any {
                !it.isJsonObject || it.asJsonObject.get("type")?.asString !in staticTypes
            }) return null
        }
        val ruleSetHashes = ruleSetFingerprints(root) ?: return null
        // An autonomous supervisor can restart a published configuration without
        // rehashing local SRS files. Do not reuse a managed disk cache in that case.
        if (autonomousRestart && ruleSetHashes.size() > 0) return null
        val context = JsonObject().apply {
            addProperty("schema", "nf-dns-cache-v1")
            addProperty("proxy", proxyId)
            addProperty("routingProfile", routeProfile)
            addProperty("clearGeneration", generation)
            if (network != null) add("physicalNetwork", JsonObject().apply {
                addProperty("boot", network.bootCount)
                addProperty("handle", network.handle)
                addProperty("interface", network.interfaceName)
                add("servers", JsonArray().apply { network.servers.forEach { add(it) } })
                addProperty("privateDnsActive", network.privateDnsActive)
                addProperty("privateDnsName", network.privateDnsName)
            })
            if (ruleSetHashes.size() > 0) add("ruleSetHashes", ruleSetHashes)
            for (key in listOf("dns", "outbounds", "endpoints", "route", "services", "network_namespace", "certificate")) {
                root.get(key)?.let { add(key, canonical(it)) }
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(canonical(context).toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
