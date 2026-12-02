package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity

/** Automatic subscription refresh must not delete a profile that still
 * participates in an explicit chain or routing choice. Never silently
 * substitute a different server or shorten a chain.
 */
internal object SubscriptionDependencyPolicy {
    fun conflicts(
        removed: List<ProxyEntity>, profiles: List<ProxyEntity>,
        groups: List<ProxyGroup>, rules: List<Pair<String, RuleEntity>>,
        removedGroupIds: Set<Long> = emptySet()
    ): List<String> {
        val ids = removed.associate { it.id to it.displayName() }
        if (ids.isEmpty()) return emptyList()
        val result = linkedSetOf<String>()
        fun add(id: Long, dependency: String) {
            val name = ids[id] ?: return
            result.add("$name -> $dependency")
        }
        for (profile in profiles) {
            if (profile.id in ids) continue
            profile.chainBean?.proxies?.forEach {
                add(it, "Proxy Chain: ${profile.displayName()}")
            }
        }
        for (group in groups) {
            if (group.id in removedGroupIds) continue
            val name = group.name.orEmpty().ifBlank { "Group ${group.id}" }
            add(group.frontProxy, "Front Proxy: $name")
            add(group.landingProxy, "Landing Proxy: $name")
        }
        for ((route, rule) in rules) {
            add(rule.outbound, "$route / ${rule.displayName()}")
        }
        return result.toList()
    }
}
