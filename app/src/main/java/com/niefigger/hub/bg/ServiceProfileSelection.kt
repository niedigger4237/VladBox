package com.niefigger.hub.bg

import android.content.Context
import android.os.Looper
import com.niefigger.hub.R
import com.niefigger.hub.bg.BaseService.State
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.runOnMainDispatcher
import kotlinx.coroutines.launch

/** Selection commands use the original service owner and lifecycle hooks. */
internal fun BaseService.Data.applySelectedProfile(service: BaseService.Interface) {
    if (destroyed || !state.canStop) return
    val owner = proxy ?: return
    val selected = DataStore.selectedProxy
    // Queued broadcasts read the latest selection. Duplicate selections
    // must not turn a successful hot switch into a full restart.
    if (selected > 0 && ((state == State.Connecting && owner.profile.id == selected) ||
            (state != State.Connecting && DataStore.currentProfile == selected))) return
    service.reload()
}

internal fun BaseService.Data.handleSelectorConfigurationChange(service: BaseService.Interface, groups: LongArray, profiles: LongArray, subscriptionRefresh: Boolean) {
    if (destroyed || !state.canStop) return
    val owner = proxy ?: return
    // Managed ordinary chains and pinned route outbounds also depend on
    // immutable profile snapshots. Config may not be ready during startup.
    val config = runCatching { owner.config }.getOrNull()
    val policy = com.niefigger.hub.fmt.SelectorRoutingPolicy
    val changedGroups = groups.toSet()
    val changedProfiles = profiles.toSet()
    val affected = config?.userSelectionDigests?.keys?.any { it in changedProfiles } == true ||
        if (subscriptionRefresh) policy.subscriptionAffected(
        config != null, owner.profile.id, config?.selectorGroupId ?: -1L,
        config?.selectorDependencyIds.orEmpty(), config?.selectorProfileTags?.keys.orEmpty(),
        changedGroups, changedProfiles
    ) else policy.configurationAffected(
        owner.profile.id, owner.profile.groupId,
        config?.selectorGroupId ?: -1L,
        config?.selectorDependencyIds.orEmpty(),
        config?.selectorDependencyGroups.orEmpty(),
        config?.selectorProfileTags?.keys.orEmpty(),
        changedGroups, changedProfiles
    )
    if (!affected) return
    val selected = DataStore.selectedProxy
    if (selected <= 0 || HubDatabase.proxyDao.getById(selected) == null) {
        if (DataStore.selectedProxy == selected) DataStore.selectedProxy = 0L
        service.stopRunner(false, (service as Context).getString(R.string.profile_empty))
        return
    }
    // The running outbound list and nested chains are immutable. Bypass
    // hot selection and rebuild through the existing service lifecycle.
    Logs.i("Managed configuration changed; rebuilding session")
    if (state == State.Waiting && !com.niefigger.hub.bg.root.ServiceControl.hasStartRule(
            com.niefigger.hub.bg.root.ServiceControl.toJson())) {
        service.stopRunner(false)
    } else service.stopRunner(true)
}

internal fun BaseService.Data.applyManagedOutboundSelection(service: BaseService.Interface, sessionId: Long, group: String, tag: String): Int {
    if (state != State.Connected || destroyed || sessionId == 0L ||
        sessionId != selectorSessionId) return -1
    val owner = proxy ?: return -1
    val config = owner.config
    if (!config.selectionsCurrent()) return -1
    // Only the application-generated top-level selector owns a profile ID.
    if (config.selectorGroupId < 0 || group != com.niefigger.hub.fmt.TAG_PROXY) return 0
    val id = config.selectorProfileTags.entries.singleOrNull { it.value == tag }?.key ?: return -1
    val profile = HubDatabase.proxyDao.getById(id) ?: return -1
    if (profile.groupId != config.selectorGroupId ||
        HubDatabase.groupDao.getById(profile.groupId)?.isSelector != true) return -1
    DataStore.selectedProxy = id
    if (DataStore.currentProfile == id) {
        binder.selectorUpdated(id)
        return 1
    }
    // Reuse the service's validation and restart fallback, including external ROOT cores.
    service.reload()
    return if (state == State.Connected && DataStore.currentProfile == id) 1
    else if (state == State.Stopping || state == State.Connecting || restartAfterStop) 2
    else -1
}

internal fun BaseService.Interface.reloadSelectedProfile(routingChanged: Boolean) {
    if (this is RootService && Looper.myLooper() != Looper.getMainLooper()) {
        val owner = data.proxy
        runOnMainDispatcher {
            if (!data.destroyed && data.proxy === owner) reload(routingChanged)
        }
        return
    }
    if (data.destroyed || data.state == State.Stopping ||
        (routingChanged && !data.state.canStop)) return
    // Validate and apply the same requested profile, even if the UI changes
    // its persisted selection while this reload is being processed.
    val requestedId = DataStore.selectedProxy
    if (requestedId == 0L) {
        if (data.adoptionInProgress) data.cancelPendingBoot = true
        stopRunner(false, (this as Context).getString(R.string.profile_empty))
        return
    }
    val requested = HubDatabase.proxyDao.getById(requestedId)
    if (requested == null) {
        if (DataStore.selectedProxy == requestedId) DataStore.selectedProxy = 0L
        if (data.adoptionInProgress) data.cancelPendingBoot = true
        stopRunner(false, (this as Context).getString(R.string.profile_empty))
        return
    }
    if (!routingChanged && canReloadSelector(requested)) {
        val owner = data.proxy
        val ent = requested
        val tag = owner?.config?.selectorProfileTags?.get(ent.id)
        if (owner != null && !tag.isNullOrBlank()) {
            val accepted = runCatching { owner.box.selectOutbound(tag) }.getOrDefault(false)
            if (accepted) {
                val title = ServiceNotification.genTitle(ent)
                DataStore.currentProfile = ent.id
                owner.displayProfileName = title
                data.binder.stateChanged(State.Connected, null)
                data.binder.selectorUpdated(ent.id)
                data.binder.launch {
                    if (data.proxy === owner && data.state == State.Connected &&
                        DataStore.currentProfile == ent.id) {
                        data.notification?.postNotificationTitle(title)
                    }
                }
                Logs.i("Selector: active profile changed to ${ent.id}")
                return
            }
            Logs.w("Selector: core rejected profile selection; restarting session")
        }
    }
    val s = data.state
    if (s == State.Waiting && !com.niefigger.hub.bg.root.ServiceControl.hasStartRule(
            com.niefigger.hub.bg.root.ServiceControl.toJson())) {
        stopRunner(false)
        return
    }
    when {
        s == State.Stopped -> startRunner()
        s.canStop -> stopRunner(true)
        else -> Logs.w("Illegal state $s when invoking use")
    }
}
