package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.group.SubscriptionDependencyPolicy

/** Called under RouteProfiles.withDependencyFence before destructive writes. */
internal object ProxyRemovalGuard {
    fun check(removed: List<ProxyEntity>, removedGroups: Set<Long> = emptySet()) {
        if (removed.isEmpty()) return
        val routes = RouteProfiles.backupSnapshot().profiles.flatMap { snapshot ->
            snapshot.rules.map { snapshot.name to it }
        }
        val conflicts = SubscriptionDependencyPolicy.conflicts(
            removed, SagerDatabase.proxyDao.getAll(), SagerDatabase.groupDao.allGroups(), routes, removedGroups)
        require(conflicts.isEmpty()) {
            "Cannot delete referenced proxy profiles. Change these dependencies first: " +
                conflicts.take(8).joinToString("; ") +
                if (conflicts.size > 8) " (+${conflicts.size - 8} more)" else ""
        }
    }
}
