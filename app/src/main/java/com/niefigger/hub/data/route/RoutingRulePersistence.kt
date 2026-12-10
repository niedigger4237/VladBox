package com.niefigger.hub.data.route

import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.RouteProfiles
import com.niefigger.hub.database.RuleEntity
import com.niefigger.hub.data.route.RuleOrderPolicy
/** Protected rule mutations; ProfileManager retains public API and event delivery. */
internal object RoutingRulePersistence {
    fun create(rule: RuleEntity, expectedProfile: String?) {
        RouteProfiles.withDependencyFence {
            requireProfile(expectedProfile) { RouteProfiles.selectedId() }
            com.niefigger.hub.bg.root.RootBootInputs.change {
                HubDatabase.instance.runInTransaction {
                    com.niefigger.hub.fmt.RouteOutboundPolicy.validateId(rule.outbound) {
                        HubDatabase.proxyDao.getById(it) != null
                    }
                    rule.userOrder = HubDatabase.rulesDao.nextOrder() ?: 1
                    rule.id = HubDatabase.rulesDao.createRule(rule)
                }
            }
        }
    }

    fun reorder(profileId: String, expected: List<RuleOrderPolicy.Entry>, desired: List<Long>) {
        RouteProfiles.withDependencyFence {
            requireProfile(profileId) { RouteProfiles.selectedId() }
            com.niefigger.hub.bg.root.RootBootInputs.change {
                HubDatabase.instance.runInTransaction {
                    val current = HubDatabase.rulesDao.allRules().map { RuleOrderPolicy.Entry(it.id, it.userOrder) }
                    val updates = RuleOrderPolicy.plan(expected, current, desired)
                    for (entry in updates) {
                        check(HubDatabase.rulesDao.updateOrder(entry.id, entry.order) == 1) { "Routing rule changed" }
                    }
                }
            }
        }
    }

    fun update(rule: RuleEntity, expectedProfile: String?, expectedRule: RuleEntity?) {
        RouteProfiles.withDependencyFence {
            requireProfile(expectedProfile) { RouteProfiles.selectedId() }
            requireRule(expectedRule) { HubDatabase.rulesDao.getById(rule.id) }
            com.niefigger.hub.fmt.RouteOutboundPolicy.validateId(rule.outbound) {
                HubDatabase.proxyDao.getById(it) != null
            }
            HubDatabase.rulesDao.updateRule(rule)
        }
    }

    fun delete(ruleId: Long, expectedProfile: String?, expectedRule: RuleEntity?) {
        RouteProfiles.withDependencyFence {
            requireProfile(expectedProfile) { RouteProfiles.selectedId() }
            requireRule(expectedRule) { HubDatabase.rulesDao.getById(ruleId) }
            HubDatabase.rulesDao.deleteById(ruleId)
        }
    }

    fun delete(rules: List<RuleEntity>) {
        RouteProfiles.withDependencyFence { HubDatabase.rulesDao.deleteRules(rules) }
    }

    /** Keep the active profile ID and its rows under the same dependency fence. */
    fun loadActiveRules(): Pair<String, List<RuleEntity>> = RouteProfiles.withDependencyFence {
        RouteProfiles.selectedId() to HubDatabase.rulesDao.allRules()
    }

    fun deleteBound(profile: String, rule: RuleEntity): Int = RouteProfiles.editActive(profile) {
        deleteBoundRow(rule,
            read = { HubDatabase.rulesDao.getById(it) },
            delete = { HubDatabase.rulesDao.deleteById(it) })
    }

    /** The caller of these two operations already holds editActive's fence. */
    fun setEnabledWithinFence(rule: RuleEntity, enabled: Boolean) {
        setEnabledRow(rule, enabled,
            read = { HubDatabase.rulesDao.getById(it) },
            update = { id, checked -> HubDatabase.rulesDao.updateEnabled(id, checked) })
    }

    fun restoreDeletedWithinFence(actions: List<Pair<Int, RuleEntity>>) {
        com.niefigger.hub.bg.root.RootBootInputs.change {
            HubDatabase.instance.runInTransaction {
                restoreDeletedRows(actions,
                    validate = { item ->
                        com.niefigger.hub.fmt.RouteOutboundPolicy.validateId(item.outbound) {
                            HubDatabase.proxyDao.getById(it) != null
                        }
                    },
                    insert = { HubDatabase.rulesDao.createRule(it) })
            }
        }
    }

    internal fun deleteBoundRow(rule: RuleEntity, read: (Long) -> RuleEntity?, delete: (Long) -> Int): Int {
        check(read(rule.id) == rule) { "Routing rule changed. Reopen rules." }
        return delete(rule.id)
    }

    internal fun setEnabledRow(
        rule: RuleEntity, enabled: Boolean,
        read: (Long) -> RuleEntity?, update: (Long, Boolean) -> Int,
    ) {
        check(read(rule.id) == rule) { "Routing rule changed. Reopen rules." }
        check(update(rule.id, enabled) == 1) { "Routing rule no longer exists" }
    }

    internal fun restoreDeletedRows(
        actions: List<Pair<Int, RuleEntity>>,
        validate: (RuleEntity) -> Unit, insert: (RuleEntity) -> Unit,
    ) {
        for ((_, item) in actions) {
            validate(item)
            insert(item)
        }
    }

    internal fun requireProfile(expectedProfile: String?, selectedId: () -> String) {
        check(expectedProfile == null || expectedProfile == selectedId()) { "Routing profile changed. Reopen rules." }
    }

    internal fun requireRule(expectedRule: RuleEntity?, readRule: () -> RuleEntity?) {
        check(expectedRule == null || readRule() == expectedRule) { "Routing rule changed. Reopen the editor." }
    }
}
