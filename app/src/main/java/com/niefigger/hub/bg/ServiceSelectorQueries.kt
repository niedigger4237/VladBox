package com.niefigger.hub.bg

import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.database.ProxyEntity

/** Read-only selector checks against the current session and persisted profile snapshots. */
internal fun BaseService.Data.readSelectorProbeTag(sessionId: Long, profileId: Long): String {
    if (state != State.Connected || destroyed || sessionId == 0L ||
        selectorSessionId != sessionId) return ""
    val owner = proxy ?: return ""
    // ROOT owns an external daemon and intentionally has no LibCore box.
    val ready = if (owner is com.niefigger.hub.bg.proto.RootProxyInstance)
        owner.isStartedForProbe() else owner.isInitialized()
    if (!ready) return ""
    val config = owner.config
    if (!config.selectionsCurrent()) return ""
    val groupId = config.selectorGroupId
    if (groupId < 0) return ""
    val tag = config.selectorProfileTags[profileId] ?: return ""
    val profile = HubDatabase.proxyDao.getById(profileId) ?: return ""
    val group = HubDatabase.groupDao.getById(groupId) ?: return ""
    val running = config.trafficMap[tag].orEmpty()
    val saved = running.singleOrNull { it.id == profileId }
    val bean = profile.requireBean()
    if (!com.niefigger.hub.bg.proto.SelectorProbePolicy.eligible(
            group.isSelector && profile.groupId == groupId,
            group.frontProxy > 0 || group.landingProxy > 0,
            running.map { it.id }.toSet() == setOf(profileId),
            profile.type == ProxyEntity.TYPE_CHAIN || profile.type == ProxyEntity.TYPE_CONFIG ||
                profile.needExternal(),
            !bean.customConfigJson.isNullOrBlank() || !bean.customOutboundJson.isNullOrBlank() ||
                !owner.profile.requireBean().customConfigJson.isNullOrBlank() ||
                DataStore.globalCustomConfig.isNotBlank(),
            saved != null && saved.type == profile.type && saved.requireBean() == bean &&
                saved.displayName() == profile.displayName(),
            config.selectorProfileTags.values.count { it == tag } == 1
        )) return ""
    return tag
}

internal fun BaseService.Interface.isSelectorReloadEligible(ent: ProxyEntity?): Boolean {
    // ROOT runs an external core; the in-process selector API cannot switch its outbound.
    // Use the normal service restart instead of silently treating the selection as applied.
    val owner = data.proxy ?: return false
    if (owner is com.niefigger.hub.bg.proto.RootProxyInstance ||
        data.state != State.Connected || !owner.isInitialized()) return false
    if (!owner.config.selectionsCurrent()) return false
    val groupId = owner.config.selectorGroupId
    if (owner.config.managedServiceMode != DataStore.serviceMode) return false
    if (groupId < 0) return false
    if (ent == null) return false
    if (ent.id == DataStore.currentProfile || ent.groupId != groupId ||
        HubDatabase.groupDao.getById(groupId)?.isSelector != true) return false
    val tag = owner.config.selectorProfileTags[ent.id] ?: return false
    // An edited profile must be rebuilt rather than selecting stale runtime options.
    val running = owner.config.trafficMap[tag]?.firstOrNull { it.id == ent.id } ?: return false
    if (running.requireBean() != ent.requireBean() ||
        running.displayName() != ent.displayName()) return false
    // Full-config overrides are merged from the startup profile, not
    // from the selected member. A change requires a fresh config.
    if (!com.niefigger.hub.fmt.SelectorRoutingPolicy.sameConfigOverride(
            owner.profile.requireBean().customConfigJson, ent.requireBean().customConfigJson)) return false
    // Explicit rules referencing the original or requested profile may depend
    // on the generated main-profile mapping. Preserve their restart semantics.
    val routeInputs = runCatching { com.niefigger.hub.database.RouteProfiles.activeInputs() }
        .getOrNull() ?: return false
    if (owner.config.routingProfileId != routeInputs.id) return false
    if (routeInputs.rules.any {
            it.enabled && (it.outbound == owner.config.mainEntId || it.outbound == ent.id)
        }) return false
    return true
}
