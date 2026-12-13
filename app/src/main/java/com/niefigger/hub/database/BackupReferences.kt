package com.niefigger.hub.database

import com.niefigger.hub.Key
import com.niefigger.hub.database.preference.KeyValuePair

/** Rules-only restore from a linked backup. Do not let an unrelated local row
 * capture a rule because another device assigned it the same numeric ID. */
internal fun BackupImportPlan.bindRules(local: List<ProxyEntity>): BackupImportPlan {
    val saved = ruleIdentities?.associateBy { it.id } ?: return this
    val byId = local.associateBy { it.id }
    val byUuid = local.filter { it.uuid.isNotBlank() }.groupBy { it.uuid }
    val resolved = hashMapOf<Long, Long>()
    fun resolve(id: Long): Long = resolved.getOrPut(id) {
        val old = requireNotNull(saved[id])
        val match = if (old.uuid.isBlank()) byId[id] else byUuid[old.uuid]?.singleOrNull()
        require(match != null && BackupRoutePolicy.sameIdentity(old, match)) { "Missing or ambiguous routing profile" }
        match.id
    }
    return mapRules(::resolve).copy(ruleIdentities = null)
}

private fun BackupImportPlan.mapRules(profile: (Long) -> Long): BackupImportPlan {
    fun map(rows: List<RuleEntity>) = rows.map {
        if (it.outbound <= 0) it else it.copy(outbound = profile(it.outbound))
    }
    return copy(legacyRules = legacyRules?.let(::map), routingBackup = routingBackup?.let { backup ->
        backup.copy(profiles = backup.profiles.map { it.copy(rules = map(it.rules)) })
    })
}

/** Whole replacements normally preserve the exported IDs. An explicit allocation
 * must rewrite the entire graph, never the UUIDs in a selection definition. */
internal fun BackupImportPlan.rekey(profileIds: Map<Long, Long>, groupIds: Map<Long, Long>): BackupImportPlan {
    fun validate(ids: Map<Long, Long>, expected: List<Long>) {
        require(ids.keys == expected.toSet() && ids.size == expected.size)
        require(ids.values.all { it in 1 until Long.MAX_VALUE } && ids.values.toSet().size == ids.size)
    }
    val physicalAndLogical = requireNotNull(profiles)
    val destinations = requireNotNull(groups)
    validate(profileIds, physicalAndLogical.map { it.id })
    validate(groupIds, destinations.map { it.id })
    fun profile(id: Long) = if (id > 0) profileIds.getValue(id) else id
    val next = mapRules(::profile).copy(
        profiles = physicalAndLogical.map { row ->
            row.copy(id = profile(row.id), groupId = groupIds.getValue(row.groupId),
                chainBean = row.chainBean?.clone()?.apply { proxies = proxies.map(::profile) })
        },
        groups = destinations.map { it.copy(id = groupIds.getValue(it.id),
            frontProxy = profile(it.frontProxy), landingProxy = profile(it.landingProxy)) },
        selections = selections.map { it.copy(logicalId = it.logicalId?.let(::profile),
            sourceId = it.sourceId?.let(groupIds::get)) },
        settings = settings?.map { entry ->
            when (entry.key) {
                Key.PROFILE_ID -> KeyValuePair(entry.key).put(profileIds[entry.long] ?: 0L)
                Key.PROFILE_GROUP -> KeyValuePair(entry.key).put(groupIds[entry.long] ?: -1L)
                else -> entry
            }
        })
    BackupProfileGraph.validate(requireNotNull(next.profiles), requireNotNull(next.groups))
    return next
}
