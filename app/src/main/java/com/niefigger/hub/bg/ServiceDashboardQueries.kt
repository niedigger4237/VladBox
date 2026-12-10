package com.niefigger.hub.bg

import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.bg.proto.isRawCoreConfig
import com.niefigger.hub.database.DataStore

/** Session-scoped Dashboard queries; invoked through the existing service Main Binder boundary. */
internal fun BaseService.Data.readDashboardProfiles(sessionId: Long): String {
    if (state != State.Connected || destroyed || sessionId == 0L ||
        selectorSessionId != sessionId) return ""
    val owner = proxy ?: return ""
    val ready = if (owner is com.niefigger.hub.bg.proto.RootProxyInstance)
        owner.isStartedForProbe() else owner.isInitialized()
    if (!ready) return ""
    val config = owner.config
    val profiles = org.json.JSONObject()
    val tags = if (owner.profile.isRawCoreConfig()) emptyMap()
        else if (config.selectorGroupId >= 0) config.selectorProfileTags
        else config.profileTagMap + (owner.profile.id to com.niefigger.hub.fmt.TAG_PROXY)
    // Cap the response well below the Binder transaction limit.
    for ((id, tag) in tags.entries.take(1500)) {
        val member = config.trafficMap[tag]?.firstOrNull { it.id == id }
            ?: owner.profile.takeIf { it.id == id } ?: continue
        profiles.put(tag, org.json.JSONObject()
            .put("name", member.displayName().take(200))
            .put("protocol", member.displayType().take(100)))
    }
    val snapshot = org.json.JSONObject().put("managedSelector", config.selectorGroupId >= 0)
        .put("profiles", profiles).toString()
    return snapshot.takeIf { it.toByteArray(Charsets.UTF_8).size <= 160_000 }
        ?: org.json.JSONObject().put("managedSelector", config.selectorGroupId >= 0).toString()
}

internal fun BaseService.Data.readActiveChainProfileId(sessionId: Long): Long {
    if (state != State.Connected || destroyed || sessionId == 0L ||
        selectorSessionId != sessionId) return 0L
    val owner = proxy ?: return 0L
    val ready = if (owner is com.niefigger.hub.bg.proto.RootProxyInstance)
        owner.isStartedForProbe() else owner.isInitialized()
    if (!ready || owner.chainStatisticsPlan == null) return 0L
    val id = DataStore.currentProfile
    return id.takeIf { it > 0 && owner.config.chainTrafficMappings.containsKey(it) } ?: 0L
}

internal fun BaseService.Data.readChainStatisticsPlan(sessionId: Long, profileId: Long): String {
    // Only the currently selected managed chain may be sampled. This
    // also invalidates an in-flight read during a selector hot switch.
    if (profileId <= 0L || getActiveChainProfileId(sessionId) != profileId) return ""
    val owner = proxy ?: return ""
    val plan = owner.chainStatisticsPlan ?: return ""
    val chain = owner.config.chainTrafficMappings[profileId] ?: return ""
    return com.niefigger.hub.bg.proto.ChainStatisticsSnapshotPolicy.encodePlan(chain, plan)
}
