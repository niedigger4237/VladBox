package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest

/** Admission for the native, network-scoped ROOT DNS store. No Android network
 * snapshot or SRS file read: the standalone core validates both at every start.
 * This policy must only be used with the matching reviewed native core. */
internal object RootNativeDnsCachePolicy {
    private val modes = setOf("tproxy", "tun2socks", "bpf2socks", "tun")
    private val staticTypes = setOf("direct", "socks", "http", "vless", "vmess",
        "trojan", "shadowsocks", "shadowtls", "hysteria", "hysteria2", "tuic",
        "wireguard", "ssh", "anytls")

    fun scope(config: String, mode: String, coreHash: String, generation: String,
              managed: Boolean, bundled: Boolean, persistent: Boolean,
              selector: Boolean, externalPlugin: Boolean): String? = runCatching {
        if (!managed || !bundled || !persistent || selector || externalPlugin ||
            mode !in modes || !coreHash.matches(Regex("[0-9a-fA-F]{64}"))) return null
        val root = JsonParser.parseString(config).asJsonObject
        val dns = root.getAsJsonObject("dns") ?: return null
        if (listOf("disable_cache", "disable_expire").any { dns.get(it)?.asBoolean == true }) return null
        if (root.getAsJsonObject("experimental")?.has("cache_file") == true) return null
        for (key in listOf("providers", "network_namespaces", "certificate_providers", "services")) {
            if (root.has(key) && root.getAsJsonArray(key).size() != 0) return null
        }
        for (key in listOf("outbounds", "endpoints")) {
            if (root.getAsJsonArray(key)?.any { it.asJsonObject.get("type")?.asString !in staticTypes } == true) return null
        }
        val sets = root.getAsJsonObject("route")?.getAsJsonArray("rule_set")
        if (sets?.any {
            val type = it.asJsonObject.get("type")?.asString.orEmpty()
            type !in setOf("", "inline", "local")
        } == true) return null
        storageScope(coreHash, generation)
    }.getOrNull()

    // Independent of profile admission: temporarily unsupported profiles may
    // retain the existing store, but must still fence core upgrades and clears.
    fun storageScope(coreHash: String, generation: String): String? {
        if (!coreHash.matches(Regex("[0-9a-fA-F]{64}"))) return null
        val identity = "nf-root-native-dns-v1\u0000" + coreHash.lowercase() + "\u0000" + generation
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Publish the opt-in only after the root-owned database was prepared.
     * The cache ID fences manual clears and core upgrades without exposing
     * credentials, and stays stable across physical network changes. */
    fun preparedConfig(config: String, directory: String, scope: String): String? = runCatching {
        if (!scope.matches(Regex("[0-9a-f]{64}")) ||
            !directory.startsWith("/") || !directory.endsWith("/nf-dns-cache-v1")) return null
        val root = JsonParser.parseString(config).asJsonObject
        val dns = root.getAsJsonObject("dns") ?: return null
        if (listOf("disable_cache", "disable_expire").any { dns.get(it)?.asBoolean == true }) return null
        val experimental = root.getAsJsonObject("experimental") ?: JsonObject()
        if (experimental.has("cache_file")) return null
        dns.addProperty("nf_root_persistent_dns", true)
        experimental.add("cache_file", JsonObject().apply {
            addProperty("enabled", true)
            addProperty("path", "$directory/cache.db")
            addProperty("cache_id", scope)
            addProperty("store_dns", true)
            addProperty("store_fakeip", false)
        })
        root.add("experimental", experimental)
        root.toString()
    }.getOrNull()
}
