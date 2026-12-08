package com.niefigger.hub.bg.root

import com.niefigger.hub.Key
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.RuleEntity
import com.niefigger.hub.database.preference.KeyValuePair
import java.io.File

/** Track configuration edits, never traffic counters or UI-only preferences. */
internal object RootBootInputs {
    private val store get() = BootInputRevision(File(RootRuntimeLayout.base, "boot-inputs"))
    fun capture(): String? =
        if (RootRuntimeLayout.ensure()) store.capture() else null
    fun matches(token: String?) = store.matches(token)
    fun <T> change(block: () -> T): T = store.change(block)

    /** Keep a pending lease until the outer transaction commits. Individual
     * DAO writes still decide whether to rotate the input revision. Metadata
     * only refreshes must not invalidate an otherwise current boot snapshot.
     * Do not initialize tracking when autonomous boot has never been used. */
    fun <T> fenceTransaction(block: () -> T): T = store.changeIf({ false }, block)

    private val keys = setOf(
        Key.PROFILE_ID, Key.SERVICE_MODE, Key.TRAFFIC_SNIFFING, Key.RESOLVE_DESTINATION,
        Key.MTU, Key.BYPASS_LAN, Key.BYPASS_LAN_IN_CORE, Key.ALLOW_ACCESS,
        Key.GLOBAL_CUSTOM_CONFIG, Key.REMOTE_DNS, Key.DIRECT_DNS, Key.ROUTE_FINAL,
        Key.DNS_MAIN, Key.DNS_ENGINE_MODE, Key.DNS_GLOBAL_STRATEGY, Key.DNS_OPTIMISTIC_WINDOW,
        Key.DNS_QUERY_TIMEOUT, Key.DNS_CACHE_CAPACITY, Key.DNS_CACHE_STORAGE,
        Key.DNS_CACHE_GENERATION, Key.ROOT_DNS_CACHE_STORAGE, Key.ROOT_DNS_CACHE_GENERATION,
        Key.DNS_BOOTSTRAP_PRESET, Key.DNS_BOOTSTRAP_ADDRESS, Key.DNS_BOOTSTRAP_TLS_NAME,
        Key.ENABLE_DNS_ROUTING, Key.ENABLE_FAKEDNS, Key.RULES_PROVIDER, Key.LOG_LEVEL,
        Key.MIXED_PORT, Key.IPV6_MODE, Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL,
        Key.APPEND_HTTP_PROXY, Key.TUN_IMPLEMENTATION, Key.GLOBAL_ALLOW_INSECURE,
        Key.ROOT_TPROXY_PORT, Key.ENABLE_CLASH_API,
        "activeDnsRulesV1", "remoteDnsPreset", "directDnsPreset", "hijackDns",
        "geoipSrsSource", "geositeSrsSource", "socksPort", "bpfBridgePort"
    )

    internal fun affectsBoot(key: String): Boolean = key in keys ||
        key.startsWith("root") || key.startsWith("tether") ||
        key.startsWith("tun") || key.startsWith("sc")

    fun preferences(delegate: KeyValuePair.Dao): KeyValuePair.Dao =
        object : KeyValuePair.Dao by delegate {
            override fun put(value: KeyValuePair): Long {
                if (!affectsBoot(value.key) || !store.tracked) return delegate.put(value)
                return store.changeIf({
                    val old = delegate[value.key]
                    old == null || old.valueType != value.valueType ||
                        !old.value.contentEquals(value.value)
                }) { delegate.put(value) }
            }
            override fun delete(key: String): Int =
                if (affectsBoot(key) && store.tracked)
                    store.changeIf({ delegate[key] != null }) { delegate.delete(key) }
                else delegate.delete(key)
            override fun reset(): Int = change { delegate.reset() }
            override fun insert(list: List<KeyValuePair>) = change { delegate.insert(list) }
        }

    fun rules(delegate: RuleEntity.Dao): RuleEntity.Dao =
        object : RuleEntity.Dao by delegate {
            override fun deleteById(ruleId: Long) = change { delegate.deleteById(ruleId) }
            override fun deleteRule(rule: RuleEntity) = change { delegate.deleteRule(rule) }
            override fun deleteRules(rules: List<RuleEntity>) = change { delegate.deleteRules(rules) }
            override fun createRule(rule: RuleEntity) = change { delegate.createRule(rule) }
            override fun updateRule(rule: RuleEntity) = change { delegate.updateRule(rule) }
            override fun updateRules(rules: List<RuleEntity>) = change { delegate.updateRules(rules) }
            override fun updateOrder(id: Long, order: Long) = change { delegate.updateOrder(id, order) }
            override fun updateEnabled(id: Long, enabled: Boolean) = change { delegate.updateEnabled(id, enabled) }
            override fun reset() = change { delegate.reset() }
            override fun insert(rules: List<RuleEntity>) = change { delegate.insert(rules) }
        }

    private fun sameProfile(old: ProxyEntity?, next: ProxyEntity): Boolean = runCatching {
        old != null && old.groupId == next.groupId && old.type == next.type &&
            old.userOrder == next.userOrder && old.uuid == next.uuid &&
            old.displayName() == next.displayName() &&
            old.requireBean() == next.requireBean()
    }.getOrDefault(false)

    fun profiles(delegate: ProxyEntity.Dao): ProxyEntity.Dao =
        object : ProxyEntity.Dao by delegate {
            override fun deleteById(proxyId: Long) = change { delegate.deleteById(proxyId) }
            override fun deleteByGroup(groupId: Long) = change { delegate.deleteByGroup(groupId) }
            override fun deleteByGroup(groupId: LongArray) = change { delegate.deleteByGroup(groupId) }
            override fun deleteProxy(proxy: ProxyEntity) = change { delegate.deleteProxy(proxy) }
            override fun deleteProxy(proxies: List<ProxyEntity>) = change { delegate.deleteProxy(proxies) }
            // Profile order participates in boot inputs; invalidate before any write.
            override fun updateUserOrder(id: Long, groupId: Long, order: Long): Int =
                change { delegate.updateUserOrder(id, groupId, order) }
            override fun updateProxy(proxy: ProxyEntity): Int =
                store.changeIf({ !sameProfile(delegate.getById(proxy.id), proxy) }) {
                    delegate.updateProxy(proxy)
                }
            override fun updateProxy(proxies: List<ProxyEntity>): Int =
                store.changeIf({ proxies.any { !sameProfile(delegate.getById(it.id), it) } }) {
                    delegate.updateProxy(proxies)
                }
            override fun addProxy(proxy: ProxyEntity) = change { delegate.addProxy(proxy) }
            override fun insert(proxies: List<ProxyEntity>) = change { delegate.insert(proxies) }
            override fun deleteAll(groupId: Long) = change { delegate.deleteAll(groupId) }
            override fun reset() = change { delegate.reset() }
        }

    private fun sameGroup(old: ProxyGroup?, next: ProxyGroup): Boolean =
        old != null && old.name == next.name && old.type == next.type &&
            old.isSelector == next.isSelector && old.frontProxy == next.frontProxy &&
            old.landingProxy == next.landingProxy && old.order == next.order

    fun groups(delegate: ProxyGroup.Dao): ProxyGroup.Dao =
        object : ProxyGroup.Dao by delegate {
            override fun deleteById(groupId: Long) = change { delegate.deleteById(groupId) }
            override fun deleteGroup(group: ProxyGroup) = change { delegate.deleteGroup(group) }
            override fun deleteGroup(groupList: List<ProxyGroup>) = change { delegate.deleteGroup(groupList) }
            override fun createGroup(group: ProxyGroup) = change { delegate.createGroup(group) }
            // Group display order is not a boot input, but retain a pending lease.
            override fun updateUserOrder(id: Long, order: Long): Int =
                fenceTransaction { delegate.updateUserOrder(id, order) }
            override fun updateGroup(group: ProxyGroup) {
                store.changeIf({ !sameGroup(delegate.getById(group.id), group) }) {
                    delegate.updateGroup(group)
                }
            }
            override fun reset() = change { delegate.reset() }
            override fun insert(groupList: List<ProxyGroup>) = change { delegate.insert(groupList) }
        }
}
