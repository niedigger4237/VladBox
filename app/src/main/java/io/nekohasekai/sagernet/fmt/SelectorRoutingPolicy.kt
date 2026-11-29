package io.nekohasekai.sagernet.fmt

internal object SelectorRoutingPolicy {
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

    fun sameConfigOverride(startup: String?, requested: String?): Boolean =
        startup.orEmpty().trim() == requested.orEmpty().trim()
}
