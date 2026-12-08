package com.niefigger.hub.database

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

    internal fun requireProfile(expectedProfile: String?, selectedId: () -> String) {
        check(expectedProfile == null || expectedProfile == selectedId()) { "Routing profile changed. Reopen rules." }
    }

    internal fun requireRule(expectedRule: RuleEntity?, readRule: () -> RuleEntity?) {
        check(expectedRule == null || readRule() == expectedRule) { "Routing rule changed. Reopen the editor." }
    }
}
