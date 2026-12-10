package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.RuleEntity

/** Validate removals before mutations, using snapshots read under the caller's fences. */
internal object SubscriptionRemovalValidation {
    fun requireSafe(
        removed: List<ProxyEntity>,
        readRouteRules: () -> List<Pair<String, RuleEntity>>,
        readProfiles: () -> List<ProxyEntity>,
        readGroups: () -> List<ProxyGroup>,
    ) {
        if (removed.isNotEmpty()) {
            val routeRules = readRouteRules()
            val conflicts = SubscriptionDependencyPolicy.conflicts(
                removed, readProfiles(), readGroups(),
                routeRules)
            require(conflicts.isEmpty()) {
                "Subscription update would remove referenced profiles. Change these dependencies first: " +
                    conflicts.take(8).joinToString("; ") +
                    if (conflicts.size > 8) " (+${conflicts.size - 8} more)" else ""
            }
        }
    }
}
