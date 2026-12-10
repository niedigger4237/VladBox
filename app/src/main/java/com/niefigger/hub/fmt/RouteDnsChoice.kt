package com.niefigger.hub.fmt

import com.niefigger.hub.config.dns.DnsTargetCatalog
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** A per-route DNS target is app metadata, not a sing-box route field. */
internal object RouteDnsChoice {
    const val KEY = "_nf_dns_target"
    val choices = listOf("" to "Automatic") + DnsTargetCatalog.entries
    private fun json(config: String): JsonObject =
        if (config.isBlank()) JsonObject() else JsonParser.parseString(config).asJsonObject
    fun read(config: String): String = runCatching { validatedTarget(config) }.getOrDefault("")
    fun validatedTarget(config: String): String {
        val marker = json(config).get(KEY) ?: return ""
        require(marker.isJsonPrimitive && marker.asJsonPrimitive.isString) { "Invalid routing DNS target" }
        return marker.asString.also { target ->
            require(choices.any { it.first == target }) { "Invalid routing DNS target" }
        }
    }
    fun label(config: String): String = runCatching {
        val target = validatedTarget(config)
        choices.first { it.first == target }.second
    }.getOrDefault("Invalid DNS target")
    fun update(config: String, target: String): String {
        require(choices.any { it.first == target }) { "Invalid DNS target" }
        val obj = json(config)
        if (target.isEmpty()) obj.remove(KEY) else obj.addProperty(KEY, target)
        return if (obj.entrySet().isEmpty()) "" else obj.toString()
    }
    fun clean(config: String): String {
        validatedTarget(config)
        return if (json(config).has(KEY)) update(config, "") else config
    }
    /** Only rules whose entire condition is meaningful during DNS lookup.
     * Do not silently discard traffic-only predicates or custom match logic. */
    fun eligible(config: String, domains: String, packages: Collection<String>,
                 ip: String, port: String, sourcePort: String, network: String, source: String, protocol: String): Boolean =
        (domains.isNotBlank() || packages.isNotEmpty()) &&
            listOf(ip, port, sourcePort, network, source, protocol).all { it.isBlank() } &&
            runCatching {
                json(clean(LogicalRulePolicy.clean(config))).entrySet().isEmpty() &&
                    LogicalRulePolicy.validatedMode(config).isEmpty()
            }.getOrDefault(false)

    /** A DNS query can only preserve application matching when the VPN
     * platform actually supplies connection owner metadata. */
    fun applicationScopeAvailable(hasPackages: Boolean, vpn: Boolean, hasUid: Boolean): Boolean =
        !hasPackages || (vpn && hasUid)

    enum class Pause { REMOTE_DISABLED, INCOMPATIBLE_CONDITIONS, APPLICATION_SCOPE_UNAVAILABLE }

    data class Decision(val server: String? = null, val rcode: String? = null, val pause: Pause? = null)

    /** Explicit choices never silently become Automatic, including when the
     * automatic DNS routing switch is off. A paused rule emits no DNS action;
     * subsequent DNS rules or final policy still apply. */
    fun explicit(target: String, eligible: Boolean, applicationScope: Boolean,
                 remote: Boolean, bootstrap: Boolean): Decision {
        require(target.isNotEmpty() && choices.any { it.first == target }) { "Invalid routing DNS target" }
        if (!eligible) return Decision(pause = Pause.INCOMPATIBLE_CONDITIONS)
        if (!applicationScope) return Decision(pause = Pause.APPLICATION_SCOPE_UNAVAILABLE)
        val resolved = resolve(target, remote, bootstrap)
            ?: return Decision(pause = Pause.REMOTE_DISABLED)
        return if (resolved == "block") Decision(rcode = "NXDOMAIN") else Decision(server = resolved)
    }

    fun pauseMessage(pause: Pause): String = when (pause) {
        Pause.REMOTE_DISABLED -> "Remote DNS is unavailable in Direct Only"
        Pause.INCOMPATIBLE_CONDITIONS -> "DNS target requires domain/application-only conditions"
        Pause.APPLICATION_SCOPE_UNAVAILABLE -> "Application DNS matching is unavailable in the current mode or no selected UID exists"
    }

    fun resolve(target: String, remote: Boolean, bootstrap: Boolean): String? = when (target) {
        "dns-remote" -> target.takeIf { remote }
        "dns-bootstrap" -> if (bootstrap) target else "dns-local"
        "dns-local", "dns-direct", "block" -> target
        else -> null
    }
}
