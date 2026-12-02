package io.nekohasekai.sagernet.database

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.fmt.RouteDnsChoice
import io.nekohasekai.sagernet.fmt.KryoConverters

internal object BackupRoutePolicy {
    fun validateRule(rule: RuleEntity) {
        require(rule.outbound >= -2L) { "Invalid routing outbound" }
        val textFields: List<String?> = listOf(rule.name, rule.config, rule.domains, rule.ip,
            rule.port, rule.sourcePort, rule.network, rule.source, rule.protocol)
        require(textFields.all { it != null }) { "Invalid routing rule fields" }
        val packages: Set<String>? = rule.packages
        require(packages != null && packages.none { it.isNullOrBlank() }) { "Invalid routing rule applications" }
        if (rule.config.isNotBlank()) {
            val json = JsonParser.parseString(rule.config)
            require(json.isJsonObject) { "Invalid routing rule JSON" }
            val dns = json.asJsonObject.get(RouteDnsChoice.KEY)
            if (dns != null) {
                require(dns.isJsonPrimitive && dns.asJsonPrimitive.isString &&
                    RouteDnsChoice.choices.any { it.first == dns.asString }) { "Invalid routing DNS target" }
            }
        }
    }

    /** Unselected Route settings are independent of the global settings backup.
     * A legacy Rules section may still obtain its modes from selected Settings.
     */
    fun preserveUnselectedRouteSettings(rows: MutableMap<String, KeyValuePair>,
                                        previous: List<KeyValuePair>, rulesSelected: Boolean, dnsSelected: Boolean) {
        val keys = mutableListOf<String>()
        if (!rulesSelected) keys.addAll(listOf(Key.ROUTE_FINAL, Key.DNS_MAIN))
        if (!dnsSelected) keys.add("activeDnsRulesV1")
        for (key in keys) {
            rows.remove(key)
            previous.firstOrNull { it.key == key }?.let { rows[key] = it }
        }
    }

    private fun sameIdentity(old: ProxyEntity, incoming: ProxyEntity): Boolean {
        if (old.type != incoming.type) return false
        if (old.uuid.isNotBlank() && incoming.uuid.isNotBlank()) return old.uuid == incoming.uuid
        return KryoConverters.serialize(old.requireBean())
            .contentEquals(KryoConverters.serialize(incoming.requireBean()))
    }

    /** All resulting active and inactive rules must reference an existing
     * profile. Retained rules cannot silently bind to a reused numeric ID.
     * A rules-only legacy file has no identity metadata: existence is the
     * strongest check available for its imported explicit outbounds.
     */
    fun validateReferences(plan: BackupImportPlan, existingProfiles: List<ProxyEntity>,
                           existingRoutes: RouteProfiles.Backup) {
        val old = existingProfiles.associateBy { it.id }
        val incoming = (plan.profiles ?: existingProfiles).associateBy { it.id }
        fun checkRules(name: String, rules: List<RuleEntity>, retained: Boolean) {
            for (rule in rules) {
                if (rule.outbound <= 0L) continue
                val next = incoming[rule.outbound]
                require(next != null) { "Missing proxy ${rule.outbound} in routing profile $name" }
                if (retained && plan.profiles != null) {
                    val previous = old[rule.outbound]
                    require(previous != null && sameIdentity(previous, next)) {
                        "Routing profile $name would reference a different proxy; restore matching Rules together"
                    }
                }
            }
        }
        if (plan.routingBackup != null) {
            plan.routingBackup.profiles.forEach { checkRules(it.name, it.rules, false) }
        } else {
            for (snapshot in existingRoutes.profiles) {
                if (snapshot.id == existingRoutes.selected && plan.legacyRules != null)
                    checkRules(snapshot.name, plan.legacyRules, false)
                else checkRules(snapshot.name, snapshot.rules, true)
            }
        }
    }
}
