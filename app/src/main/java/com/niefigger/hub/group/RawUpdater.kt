package com.niefigger.hub.group

import com.niefigger.hub.subscription.http.SubscriptionAcquisition
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import com.niefigger.hub.subscription.http.SubscriptionResponseMetadata
import com.niefigger.hub.subscription.refresh.SubscriptionInitialPersistence
import com.niefigger.hub.bg.SubscriptionUpdater
import com.niefigger.hub.R
import com.niefigger.hub.GroupType
import com.niefigger.hub.util.android.app
import com.niefigger.hub.subscription.parse.SubscriptionClashParser
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.subscription.parse.SubscriptionJsonParser
import com.niefigger.hub.subscription.refresh.SubscriptionPreparation
import com.niefigger.hub.subscription.refresh.SubscriptionRefreshAdmission
import com.niefigger.hub.subscription.refresh.SubscriptionRefreshMutation
import com.niefigger.hub.subscription.refresh.SubscriptionRefreshPolicy
import com.niefigger.hub.subscription.refresh.SubscriptionRemovalValidation
import com.niefigger.hub.bg.ProcessRuntimeState
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Suppress("EXPERIMENTAL_API_USAGE")
object RawUpdater : GroupUpdater() {
    private fun reportProfiles(beans: List<AbstractBean>): Int {
        val counts = com.niefigger.hub.subscription.http.SubscriptionTopology.count(beans)
        try {
            val snapshot = com.niefigger.hub.subscription.http.SubscriptionSnapshot(app.cacheDir)
            if (DataStore.logLevel > 0) snapshot.save(counts) else snapshot.clear()
        } catch (_: Exception) { /* Reporting is independent of persistence. */ }
        return counts.local
    }


    /** First import: do not publish a group until a valid response and its
     * initial profiles can be committed together. Manual empty groups remain
     * a separate editor operation. */
    internal suspend fun importNew(group: ProxyGroup, allowDeviceRetry: Boolean = false,
        selection: SelectionImport? = null): ImportOutcome? {
        require(group.id == 0L && group.type == GroupType.SUBSCRIPTION)
        group.initializeDefaultValues()
        val subscription = requireNotNull(group.subscription)
        val ui = GroupManager.userInterface
        if ((subscription.updateWhenConnectedOnly || SubscriptionResolver.isCleartext(subscription.link)) &&
            !ProcessRuntimeState.serviceState.connected) {
            if (ui == null || !ui.confirm(app.getString(R.string.update_subscription_warning))) return null
        }
        val loaded = SubscriptionAcquisition.loadForImport(group, subscription, allowDeviceRetry)
        val prepared = SubscriptionPreparation.prepare(loaded.proxies, group, subscription) { profiles, groupId ->
            forceResolve(profiles, groupId)
        }
        val context = currentCoroutineContext()
        context.ensureActive()
        val mutation = SubscriptionRefreshMutation()
        RouteProfiles.withDependencyFence {
            context.ensureActive()
            com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
                HubDatabase.instance.runInTransaction {
                    context.ensureActive()
                    AutoSelectTopologyPolicy.requireGroup(group, prepared.beans) { HubDatabase.proxyDao.getById(it) }
                    loaded.metadata?.let { SubscriptionResponseMetadata.apply(it, group, subscription) }
                    subscription.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
                    SubscriptionInitialPersistence.insert(group, prepared, mutation,
                        nextOrder = { HubDatabase.groupDao.nextOrder() },
                        insertGroup = { HubDatabase.groupDao.createGroup(it) },
                        insertProfile = { HubDatabase.proxyDao.addProxy(it) },
                        countByGroup = { HubDatabase.proxyDao.countByGroup(it) })
                }
            }
        }
        val result = selection?.let {
            try { UserAutoSelectStore.createImported(group, mutation.changedIds, it) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { ImportedSelection(ImportOutcome.FAILED) }
        }
        val loopbackCount = reportProfiles(prepared.beans)
        // No publication or scheduling until the group and profiles commit.
        try { GroupManager.iterator { groupAdd(group) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        if (result != null) {
            Logs.i("Auto Select import: ${result.outcome}, members=${result.count}")
            result.profile?.let { profile ->
                try {
                    result.newGroup?.let { target -> GroupManager.iterator { groupAdd(target) } }
                    NieFiggerHub.notifySelectorChanged(listOf(profile.groupId), listOf(profile.id))
                    ProfileManager.iterator { onAdd(profile) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { Logs.w("Auto Select import: notification failed") }
            }
        }
        try { SubscriptionUpdater.reconfigureUpdater() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        try { NieFiggerHub.notifySelectorChanged(listOf(group.id), mutation.changedIds) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        try { ui?.onUpdateSuccess(group, mutation.changed, mutation.added, mutation.updated,
            mutation.deleted, prepared.duplicates, true, loopbackCount) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        return result?.outcome
    }

    override suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    ) {

        val previousGroupName = proxyGroup.name
        val link = subscription.link
        val loaded = SubscriptionAcquisition.load(proxyGroup, subscription, link)

        val prepared = SubscriptionPreparation.prepare(loaded.proxies, proxyGroup, subscription) { profiles, groupId ->
            forceResolve(profiles, groupId)
        }
        val duplicate = prepared.duplicates

        val mutation = SubscriptionRefreshMutation()
        var committed: Pair<ProxyGroup, SubscriptionBean>? = null
        // Route profiles and subscription removals share a process-wide file
        // fence before the Room transaction; inactive snapshots are fresh.
        val refreshContext = currentCoroutineContext()
        refreshContext.ensureActive()
        RouteProfiles.withDependencyFence {
        refreshContext.ensureActive()
        // Individual DAO leases end before Room commits. Keep a single
        // outer boot lease over the entire transaction and selection cleanup.
        com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
        HubDatabase.instance.runInTransaction {
            refreshContext.ensureActive()
            // Re-read after network I/O. Do not resurrect a deleted group or
            // overwrite settings edited while the refresh was in progress.
            val (current, settings) = SubscriptionRefreshAdmission.requireCurrent(
                HubDatabase.groupDao.getById(proxyGroup.id), subscription, link, byUser
            ) { ProcessRuntimeState.serviceState.connected }
            AutoSelectTopologyPolicy.requireGroup(current, prepared.beans) { HubDatabase.proxyDao.getById(it) }
            val exists = HubDatabase.proxyDao.getByGroup(proxyGroup.id)
            val localChains = exists.filter { it.chainBean != null }
            val plan = SubscriptionRefreshPolicy.match(exists.filter { it.chainBean == null }, prepared.beans)
            if (plan.removesAutoSelect) {
                throw com.niefigger.hub.subscription.error.subscriptionFailure(
                    com.niefigger.hub.subscription.error.SubscriptionError.AUTO_SELECT_REFRESH_LOSS)
            }
            SubscriptionRemovalValidation.requireSafe(
                plan.removed,
                readRouteRules = {
                    val routes = RouteProfiles.backupSnapshot()
                    routes.profiles.flatMap { snapshot ->
                        snapshot.rules.map { snapshot.name to it }
                    }
                },
                readProfiles = { HubDatabase.proxyDao.getAll() },
                readGroups = { HubDatabase.groupDao.allGroups() },
            )
            val inserted = linkedSetOf<Long>()
            mutation.apply(proxyGroup, plan, localChains,
                addProxy = { HubDatabase.proxyDao.addProxy(it).also(inserted::add) },
                updateProxy = { HubDatabase.proxyDao.updateProxy(it) },
                deleteProxy = { HubDatabase.proxyDao.deleteProxy(it) },
                countByGroup = { HubDatabase.proxyDao.countByGroup(it) },
            )

            UserAutoSelectStore.afterRefresh(current, inserted)

            // Keep user edits to group name and settings made during download.
            loaded.metadata?.let { snapshot ->
                settings.subscriptionUserinfo = snapshot.userinfo
                if (current.name == previousGroupName && snapshot.remoteName != null)
                    current.name = snapshot.remoteName
            }
            settings.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
            HubDatabase.groupDao.updateGroup(current)
            committed = current to settings
        }
        if (DataStore.selectedProxy in mutation.deletedIds) DataStore.selectedProxy = 0L
        }
        }
        val (updatedGroup, updatedSettings) = checkNotNull(committed)
        proxyGroup.name = updatedGroup.name
        proxyGroup.subscription = updatedSettings
        val loopbackCount = reportProfiles(prepared.beans)
        // Only send the event after Room commits and the boot fence is
        // released, so a required restart can capture the new revision.
        if (mutation.changed > 0 || mutation.reordered || previousGroupName != proxyGroup.name)
            // A remote group rename may affect the service notification title.
            // Keep the conservative group-change path for that rare case.
            NieFiggerHub.notifySelectorChanged(listOf(proxyGroup.id), mutation.changedIds,
                subscriptionRefresh = previousGroupName == proxyGroup.name)
        // Reporting is not part of the committed transaction. A dismissed
        // activity must not turn a successful refresh into a second failure.
        try {
            userInterface?.onUpdateSuccess(
                proxyGroup, mutation.changed, mutation.added, mutation.updated, mutation.deleted, duplicate, byUser, loopbackCount
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun parseRaw(text: String, fileName: String = "", onXrayChains: ((List<XrayJsonImport.ImportedChain>) -> Unit)? = null, onXrayProfiles: (() -> Unit)? = null): List<AbstractBean>? =
        SubscriptionFormatParser.parseRaw(text, fileName, onXrayChains, onXrayProfiles, allowAutoSelectDefinitions = true)

    fun clashCipher(cipher: String): String = SubscriptionClashParser.clashCipher(cipher)

    fun parseWireGuard(conf: String): List<WireGuardBean> = SubscriptionFormatParser.parseWireGuard(conf)

    fun parseJSON(json: Any, fileName: String = ""): List<AbstractBean> =
        SubscriptionJsonParser.parseJSON(json, fileName)
}
