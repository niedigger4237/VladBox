package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonParser

/** Only the bundled ROOT executable supports this private transport.
 * Never rewrite raw JSON or local transports with user-supplied dialer options.
 */
internal object RootSystemDnsPolicy {
    const val TYPE = "nf-android-system"

    fun apply(config: String, managed: Boolean, bundled: Boolean, sdk: Int): String {
        if (!managed || !bundled || sdk < 29) return config
        val root = JsonParser.parseString(config).asJsonObject
        val dns = root.get("dns")?.takeIf { it.isJsonObject }?.asJsonObject ?: return config
        val servers = dns.get("servers")?.takeIf { it.isJsonArray }?.asJsonArray ?: return config
        var changed = false
        for (entry in servers) {
            if (!entry.isJsonObject) continue
            val server = entry.asJsonObject
            if (server.get("type")?.asString != "local" ||
                server.get("tag")?.asString !in setOf("dns-local", "dns-direct") ||
                server.entrySet().any { it.key !in setOf("type", "tag") }) continue
            server.addProperty("type", TYPE)
            changed = true
        }
        return if (changed) root.toString() else config
    }
}
