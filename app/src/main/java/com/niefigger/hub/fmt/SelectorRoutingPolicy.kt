package com.niefigger.hub.fmt

internal object SelectorRoutingPolicy {
    fun allocateName(name_: String, selectorNames: MutableList<String>, reservedTags: Set<String>): String {
        var name = name_
        var count = 0
        while (selectorNames.contains(name) || name in reservedTags ||
            name.matches(Regex("g-\\d+|c-\\d+-\\d+-\\d+"))) {
            count++
            name = "$name_-$count"
        }
        selectorNames.add(name)
        return name
    }

    /** Selector entries override the ordinary main tag and generated hop tags. */
    fun proposedHopTag(
        chainId: Long, index: Int, lastIndex: Int, profileId: Long,
        selector: Boolean, selectorName: () -> String,
    ): String = when {
        selector && index == 0 -> selectorName()
        chainId == 0L && index == 0 -> "proxy"
        index == lastIndex -> "g-$profileId"
        else -> "c-$chainId-$index-$profileId"
    }

    // Share only internal ingress hops; the logical entry identifies a member.
    fun shareIngress(selector: Boolean, index: Int, lastIndex: Int): Boolean =
        index == lastIndex && (!selector || index != 0)

    // Positive IDs pin a specific member; only the default proxy follows Selector.
    fun explicitRouteTag(selector: Boolean, mainId: Long, targetId: Long, tags: Map<Long, String>): String =
        if (!selector && mainId == targetId) "proxy" else tags[targetId].orEmpty()

    /** A subscription event carries changed IDs and group IDs. Ordinary
     * sessions only rebuild for a used profile or group-only configuration
     * change; managed selectors also rebuild when their membership changes. */
    fun configurationAffected(
        mainId: Long, mainGroup: Long, selectorGroup: Long,
        dependencyIds: Set<Long>, dependencyGroups: Set<Long>, selectorMembers: Set<Long>,
        changedGroups: Set<Long>, changedProfiles: Set<Long>
    ): Boolean =
        (selectorGroup >= 0 && (selectorGroup in changedGroups ||
            changedGroups.any { it in dependencyGroups })) ||
            changedProfiles.any { it == mainId || it in dependencyIds || it in selectorMembers } ||
            (changedProfiles.isEmpty() && changedGroups.any { it == mainGroup || it in dependencyGroups })

    /** Subscription changes cannot change group Front/Landing/Selector settings.
     * Membership and ordering matter only in the actual managed selector group.
     * All other paths are identified by their concrete runtime dependency IDs.
     * During startup the dependency graph may not yet be available: fail safe. */
    fun subscriptionAffected(
        configReady: Boolean, mainId: Long, selectorGroup: Long,
        dependencyIds: Set<Long>, selectorMembers: Set<Long>,
        changedGroups: Set<Long>, changedProfiles: Set<Long>
    ): Boolean {
        if (changedGroups.isEmpty() && changedProfiles.isEmpty()) return false
        if (!configReady) return true
        return (selectorGroup >= 0 && selectorGroup in changedGroups) ||
            changedProfiles.any { it == mainId || it in dependencyIds || it in selectorMembers }
    }

    fun sameConfigOverride(startup: String?, requested: String?): Boolean =
        startup.orEmpty().trim() == requested.orEmpty().trim()
}
