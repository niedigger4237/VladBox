package com.niefigger.hub.database

/** Validate the stored physical graph without expanding nested chains into
 * potentially exponentially large lists. Match the runtime depth limit.
 * Group hops use physical chains, not another group's front/landing hops.
 */
internal object BackupProfileGraph {
    fun validate(profiles: List<ProxyEntity>, groups: List<ProxyGroup>) {
        val byId = profiles.associateBy { it.id }
        val members = profiles.groupBy { it.groupId }
        val groupIds = groups.mapTo(hashSetOf()) { it.id }
        require(profiles.all { it.groupId in groupIds }) { "Backup profile has no group" }
        for (group in groups) {
            for (hop in listOf(group.frontProxy, group.landingProxy)) {
                require(hop <= 0L || hop in byId) { "Missing backup group proxy: ${group.id}" }
            }
        }
        for (group in groups) {
            AutoSelectTopologyPolicy.requireGroup(group,
                members[group.id].orEmpty().map { it.requireBean() },
                // Nested edges are checked once by the memoized depth pass below.
                { id -> byId[id]?.takeIf { it.isAutoGroup() || it.configBean?.let(AutoSelectTopologyPolicy::handshake) == true } })
        }
        val visiting = hashSetOf<Long>()
        val depths = hashMapOf<Long, Int>()
        fun depth(id: Long, ancestors: Int): Int {
            val entity = byId[id] ?: error("Missing backup chain member: $id")
            if (ancestors > 0 && entity.configBean?.let(AutoSelectTopologyPolicy::handshake) == true)
                throw com.niefigger.hub.config.wireguard.proton.HandshakeIssue(
                    com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code.HD_GROUP)
            if (ancestors > 0 && entity.isAutoGroup()) throw AutoSelectTopologyConflict()
            depths[id]?.let {
                require(ancestors + it <= 32) { "Backup chain nesting exceeds 32 levels" }
                return it
            }
            val children = entity.chainBean?.proxies ?: return 0
            require(ancestors < 32) { "Backup chain nesting exceeds 32 levels" }
            require(visiting.add(id)) { "Circular backup chain: $id" }
            require(children.isNotEmpty()) { "Empty backup chain: $id" }
            try {
                val result = 1 + children.maxOf { depth(it, ancestors + 1) }
                require(ancestors + result <= 32) { "Backup chain nesting exceeds 32 levels" }
                depths[id] = result
                return result
            } finally {
                visiting.remove(id)
            }
        }
        profiles.forEach { depth(it.id, 0) }
    }
}
