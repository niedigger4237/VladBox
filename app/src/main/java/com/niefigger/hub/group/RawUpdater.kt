package com.niefigger.hub.group

import com.niefigger.hub.subscription.http.SubscriptionAcquisition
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

    override suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    ) {

        val previousGroupName = proxyGroup.name
        val link = subscription.link
        val proxies = SubscriptionAcquisition.load(proxyGroup, subscription, link)

        val prepared = SubscriptionPreparation.prepare(proxies, proxyGroup, subscription) { profiles, groupId ->
            forceResolve(profiles, groupId)
        }
        val duplicate = prepared.duplicates

        val mutation = SubscriptionRefreshMutation()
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
            val exists = HubDatabase.proxyDao.getByGroup(proxyGroup.id)
            val localChains = exists.filter { it.chainBean != null }
            val plan = SubscriptionRefreshPolicy.match(exists.filter { it.chainBean == null }, prepared.beans)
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
            mutation.apply(proxyGroup, plan, localChains,
                addProxy = { HubDatabase.proxyDao.addProxy(it) },
                updateProxy = { HubDatabase.proxyDao.updateProxy(it) },
                deleteProxy = { HubDatabase.proxyDao.deleteProxy(it) },
                countByGroup = { HubDatabase.proxyDao.countByGroup(it) },
            )

            // Keep user edits to group name and settings made during download.
            if (current.name == previousGroupName) current.name = proxyGroup.name
            settings.subscriptionUserinfo = subscription.subscriptionUserinfo
            settings.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
            HubDatabase.groupDao.updateGroup(current)
            proxyGroup.name = current.name
            proxyGroup.subscription = settings
        }
        if (DataStore.selectedProxy in mutation.deletedIds) DataStore.selectedProxy = 0L
        }
        }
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
                proxyGroup, mutation.changed, mutation.added, mutation.updated, mutation.deleted, duplicate, byUser
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun parseRaw(text: String, fileName: String = "", onXrayChains: ((List<XrayJsonImport.ImportedChain>) -> Unit)? = null, onXrayProfiles: (() -> Unit)? = null): List<AbstractBean>? =
        SubscriptionFormatParser.parseRaw(text, fileName, onXrayChains, onXrayProfiles)

    fun clashCipher(cipher: String): String = SubscriptionClashParser.clashCipher(cipher)

    fun parseWireGuard(conf: String): List<WireGuardBean> = SubscriptionFormatParser.parseWireGuard(conf)

    fun parseJSON(json: Any, fileName: String = ""): List<AbstractBean> =
        SubscriptionJsonParser.parseJSON(json, fileName)
}
