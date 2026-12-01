package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonParser

/** Without a native recovery pause contract, a retained WireGuard core may
 * continue handshake retries, rebind or restart while Service Control waits.
 * Reuse the supervisor's existing full-cycle STOP/START only for configurations
 * that actually instantiate a WireGuard/AWG endpoint or legacy outbound.
 * TUN already uses that path; unrelated profiles keep their fast native pause.
 */
internal object RootServiceControlCyclePolicy {
    fun requiresFullCycle(retainsCore: Boolean, armed: Boolean, coreConfig: String): Boolean {
        if (!retainsCore || !armed) return false
        return runCatching {
            val root = JsonParser.parseString(coreConfig).asJsonObject
            listOf("endpoints", "outbounds").any { key ->
                root.get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.any { item ->
                    item.isJsonObject && item.asJsonObject.get("type")
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                        ?.asString == "wireguard"
                } == true
            }
        }.getOrDefault(false) // malformed core configuration is rejected by core check
    }
}
