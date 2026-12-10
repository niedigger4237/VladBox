package com.niefigger.hub.database

import com.niefigger.hub.data.route.RoutingRulePersistence
/** Reset only the routing profile for which the user confirmed the operation. */
internal object RouteRuleReset {
    fun reset(expectedProfile: String) = RouteProfiles.withDependencyFence {
        resetWithinFence(
            expectedProfile,
            selectedId = { RouteProfiles.selectedId() },
            resetRules = { HubDatabase.rulesDao.reset() },
            markRulesNotCreated = { DataStore.rulesFirstCreate = false },
        )
    }

    /** The caller holds the dependency fence through both writes. */
    internal fun resetWithinFence(
        expectedProfile: String,
        selectedId: () -> String,
        resetRules: () -> Unit,
        markRulesNotCreated: () -> Unit,
    ) {
        RoutingRulePersistence.requireProfile(expectedProfile, selectedId)
        resetRules()
        markRulesNotCreated()
    }
}
