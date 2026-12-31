package com.niefigger.hub.fmt

import com.niefigger.hub.config.wireguard.proton.HandshakeIssue
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.google.gson.JsonParser
import com.niefigger.hub.config.wireguard.proton.ProtonHandshake
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.config.ManagedHandshake

internal object HandshakeRuntime {
    // Never fall through to a raw full-core profile, including escaped JSON keys.
    fun rejectRaw(raw: String) {
        if (com.niefigger.hub.fmt.config.MasqueHandshake.KEY !in raw && ProtonHandshake.KEY !in raw && "\\u" !in raw) return
        val parsed = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
        require(parsed != null && com.niefigger.hub.fmt.config.MasqueHandshake.KEY !in parsed.toString() && parsed.get("endpoints")?.takeIf { it.isJsonArray }
            ?.asJsonArray?.none { it.isJsonObject && it.asJsonObject.has(ProtonHandshake.KEY) } != false) {
            "HD3 requires a managed Proton profile"
        }
    }

    fun admit(vpn: Boolean, supported: Boolean, bypass: Boolean, custom: Boolean, rules: Boolean, dns: String?) {
        if (!vpn) throw HandshakeIssue(Code.HD_VPN)
        if (!supported) throw HandshakeIssue(Code.HD_CORE)
        if (bypass) throw HandshakeIssue(Code.HD_CAPTURE)
        HandshakeIssue.checked(Code.HD_ROUTING) {
            require(!custom && !rules && JsonParser.parseString(dns ?: "[]").asJsonArray.size() == 0)
        }
    }

    private const val DNS_RULES = """[{"port":[53],"action":"hijack-dns"}]"""
    fun dnsRules() = JsonParser.parseString(DNS_RULES).asJsonArray

    fun compose(bean: ConfigBean, managed: String): String {
        require(ManagedHandshake.isHandshake(bean))
        val profile = JsonParser.parseString(ManagedHandshake.export(bean)).asJsonObject
        val base = JsonParser.parseString(managed).asJsonObject
        for (key in listOf("log", "inbounds", "experimental")) base.get(key)?.let { profile.add(key, it) }
        val route = profile.getAsJsonObject("route")
        route.addProperty("auto_detect_interface", true)
        route.add("rules", dnsRules())
        return profile.toString()
    }
}
