package com.niefigger.hub.fmt

import com.google.gson.JsonParser
import com.niefigger.hub.config.wireguard.proton.ProtonHandshake
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.config.ProtonWarpProfile

internal object HandshakeRuntime {
    // Never fall through to a raw full-core profile, including escaped JSON keys.
    fun rejectRaw(raw: String) {
        if (ProtonHandshake.KEY !in raw && "\\u" !in raw) return
        val parsed = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
        require(parsed != null && parsed.get("endpoints")?.takeIf { it.isJsonArray }
            ?.asJsonArray?.none { it.isJsonObject && it.asJsonObject.has(ProtonHandshake.KEY) } != false) {
            "HD3 requires a managed Proton profile"
        }
    }

    fun admit(vpn: Boolean, supported: Boolean, bypass: Boolean, custom: Boolean, rules: Boolean, dns: String?) {
        require(vpn && supported) { "HD3 requires the experimental embedded VPN core and an IPv4 tunnel" }
        require(!bypass) { "HD3 requires full VPN capture without bypass, LAN access or per-app rules" }
        require(!custom && !rules && JsonParser.parseString(dns ?: "[]").asJsonArray.size() == 0) {
            "HD3 requires a clean routing profile without overrides, additional rules or FakeIP"
        }
    }

    private const val DNS_RULES = """[{"port":[53],"action":"hijack-dns"}]"""
    fun dnsRules() = JsonParser.parseString(DNS_RULES).asJsonArray

    fun compose(bean: ConfigBean, managed: String): String {
        require(ProtonWarpProfile.isHandshake(bean))
        val profile = JsonParser.parseString(ProtonWarpProfile.export(bean)).asJsonObject
        val base = JsonParser.parseString(managed).asJsonObject
        for (key in listOf("log", "inbounds", "experimental")) base.get(key)?.let { profile.add(key, it) }
        val route = profile.getAsJsonObject("route")
        route.addProperty("auto_detect_interface", true)
        route.add("rules", dnsRules())
        return profile.toString()
    }
}
