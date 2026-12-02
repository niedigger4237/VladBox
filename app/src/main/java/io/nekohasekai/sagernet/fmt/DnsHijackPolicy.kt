package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Decide managed core sniffing independently of the general sniff toggle. */
internal object DnsHijackPolicy {
    enum class Sniff { NONE, DNS_ONLY, ALL }
    data class Plan(val sniff: Sniff, val protocol: Boolean, val port: Boolean)

    /** Custom JSON is allowed to override routing. Detect a changed generated
     * prefix rather than claiming that the selected interception is effective.
     * Exact prefix comparison is deliberately conservative, not a core emulator. */
    fun retainsGeneratedHead(config: JsonObject, expected: JsonArray): Boolean {
        if (expected.size() == 0) return true
        val route = config.get("route")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        val rules = route.get("rules")?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        return rules.size() >= expected.size() && (0 until expected.size()).all { rules[it] == expected[it] }
    }

    fun plan(mode: String, generalSniff: Boolean): Plan {
        val protocol = mode == "both" || mode == "protocol"
        val port = mode == "both" || mode == "port"
        return Plan(
            when {
                generalSniff -> Sniff.ALL
                protocol -> Sniff.DNS_ONLY
                else -> Sniff.NONE
            },
            protocol,
            port
        )
    }
}
