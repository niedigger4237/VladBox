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
        selection: SelectionOverride? = null, review: com.niefigger.hub.subscription.parse.ReviewDecision? = null): String? {
        require(group.id == 0L && group.type == GroupType.SUBSCRIPTION)
        group.initializeDefaultValues()
        val subscription = requireNotNull(group.subscription)
        val ui = GroupManager.userInterface
        if ((subscription.updateWhenConnectedOnly || SubscriptionResolver.isCleartext(subscription.link)) &&
            !ProcessRuntimeState.serviceState.connected) {
            if (ui == null || !ui.confirm(app.getString(R.string.update_subscription_warning))) return null
        }
        val loaded = SubscriptionAcquisition.loadForImport(group, subscription, allowDeviceRetry, review)
        val prepared = SubscriptionPreparation.prepare(loaded.proxies, group, subscription) { profiles, groupId ->
            forceResolve(profiles, groupId)
        }
        val receipt = persistNew(group, loaded, prepared, selection, SelectionDefaults.read())
        val (mutation, result, excluded) = receipt
        val loopbackCount = (reportProfiles(prepared.beans) - excluded).coerceAtLeast(0)
        Logs.i(receipt.report.summary(group.id, receipt))
        // No publication or scheduling until the group and profiles commit.
        try { GroupManager.iterator { groupAdd(group) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        publishSelection(result)
        try { SubscriptionUpdater.reconfigureUpdater() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        try { NieFiggerHub.notifySelectorChanged(listOf(group.id), mutation.changedIds) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        val notice = receipt.report.notice(receipt)
        try { ui?.onUpdateSuccess(group, mutation.changed, mutation.added, mutation.updated,
            mutation.deleted, prepared.duplicates, true, loopbackCount, notice?.takeIf { loopbackCount > 0 }) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Logs.w(e) }
        return notice
    }

    internal data class Receipt(val mutation: SubscriptionRefreshMutation, val result: ImportedSelection?,
        val excluded: Int, val decision: SelectionDecision, val fallback: Boolean, val report: SelectionReport,
        val removed: Int = 0, val retained: Int = 0)

    internal suspend fun persistNew(group: ProxyGroup, loaded: SubscriptionAcquisition.Loaded,
        prepared: SubscriptionRefreshPolicy.Prepared, selection: SelectionOverride?, defaults: SelectionDefaults): Receipt {
        require(group.id == 0L)
        val subscription = requireNotNull(group.subscription)
        val context = currentCoroutineContext()
        context.ensureActive()
        selection?.applyTo(subscription)
        // A fresh source cannot own a stored definition, even for a copied import.
        subscription.generalSelection = ""
        val report = SelectionReport(defaults, group, prepared)
        val decision = SubscriptionSelection.decide(group, prepared.beans, defaults)
        var mutation = SubscriptionRefreshMutation()
        var result: ImportedSelection? = null
        var fallback = false
        fun insert() {
            val admitted = if (decision.clean && (!fallback || decision.providerReady))
                prepared.copy(beans = prepared.beans.filterNot(SubscriptionSelection::local)) else prepared
            HubDatabase.instance.runInTransaction {
                context.ensureActive()
                AutoSelectTopologyPolicy.requireGroup(group, prepared.beans) { HubDatabase.proxyDao.getById(it) }
                loaded.metadata?.let { SubscriptionResponseMetadata.apply(it, group, subscription) }
                subscription.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
                SubscriptionInitialPersistence.insert(group, admitted, mutation,
                    nextOrder = { HubDatabase.groupDao.nextOrder() },
                    insertGroup = { HubDatabase.groupDao.createGroup(it) },
                    insertProfile = { HubDatabase.proxyDao.addProxy(it) },
                    countByGroup = { HubDatabase.proxyDao.countByGroup(it) })
                if (!fallback) result = UserAutoSelectStore.reconcile(group, decision)
                if (result != null) HubDatabase.groupDao.updateGroup(group)
                context.ensureActive()
            }
        }
        RouteProfiles.withDependencyFence {
            com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
                try { insert() } catch (e: SelectionRetry) {
                    report.failure = e.reason
                    fallback = true
                    group.id = 0
                    subscription.generalSelection = ""
                    mutation = SubscriptionRefreshMutation()
                    insert()
                }
            }
        }
        val excluded = if (decision.clean && (!fallback || decision.providerReady)) decision.locals else 0
        return Receipt(mutation, result, excluded, decision, fallback, report)
    }

    private suspend fun publishSelection(result: ImportedSelection?) {
        val profile = result?.profile ?: return
        try {
            NieFiggerHub.notifySelectorChanged(listOf(profile.groupId), listOf(profile.id))
            ProfileManager.iterator { onAdd(profile) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { Logs.w("Auto Select notification failed") }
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

        val receipt = persistRefresh(proxyGroup, subscription, loaded, prepared, byUser, previousGroupName, link, SelectionDefaults.read())
        val (mutation, result, excluded) = receipt
        val loopbackCount = (reportProfiles(prepared.beans) - excluded).coerceAtLeast(0)
        publishSelection(result)
        Logs.i(receipt.report.summary(proxyGroup.id, receipt))
        val notice = if (byUser) receipt.report.notice(receipt) else null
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
                proxyGroup, mutation.changed, mutation.added, mutation.updated, mutation.deleted, duplicate, byUser, loopbackCount, notice
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
        }
    }

    internal suspend fun persistRefresh(proxyGroup: ProxyGroup, subscription: SubscriptionBean,
        loaded: SubscriptionAcquisition.Loaded, prepared: SubscriptionRefreshPolicy.Prepared, byUser: Boolean,
        previousGroupName: String?, link: String, defaults: SelectionDefaults): Receipt {
        var mutation = SubscriptionRefreshMutation()
        var fallback = false
        var result: ImportedSelection? = null
        var removed = 0
        var retained = 0
        var excluded = 0
        lateinit var report: SelectionReport
        lateinit var decision: SelectionDecision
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
        fun applyRefresh() = HubDatabase.instance.runInTransaction {
            refreshContext.ensureActive()
            // Re-read after network I/O. Do not resurrect a deleted group or
            // overwrite settings edited while the refresh was in progress.
            val (current, settings) = SubscriptionRefreshAdmission.requireCurrent(
                HubDatabase.groupDao.getById(proxyGroup.id), subscription, link, byUser
            ) { ProcessRuntimeState.serviceState.connected }
            AutoSelectTopologyPolicy.requireGroup(current, prepared.beans) { HubDatabase.proxyDao.getById(it) }
            val exists = HubDatabase.proxyDao.getByGroup(proxyGroup.id)
            val localChains = exists.filter { it.chainBean != null }
            if (!fallback) report = SelectionReport(defaults, current, prepared)
            val hadReference = settings.generalSelection.isNotEmpty()
            report.existing = UserAutoSelectStore.validatedGeneral(current)?.id
            report.invalid = hadReference && report.existing == null
            report.active = ProcessRuntimeState.serviceState.started
            report.previousLocal = exists.count { SubscriptionSelection.localTransport(it.requireBean()) }
            val linked = UserAutoSelectStore.hasSubscribers(current.id)
            decision = SubscriptionSelection.decide(current, prepared.beans, defaults,
                previousLocal = report.previousLocal > 0, linked = linked)
            val clean = decision.clean && (!fallback || decision.providerReady ||
                (linked && report.failure != SelectionFailure.NO_USABLE_REPLACEMENT))
            val dependencies by lazy { HubDatabase.proxyDao.getAll() }
            val groups by lazy { HubDatabase.groupDao.allGroups() }
            val rules by lazy { RouteProfiles.backupSnapshot().profiles.flatMap { route ->
                route.rules.map { route.name to it }
            } }
            val cleanup = com.niefigger.hub.subscription.refresh.LoopbackCleanup.prepare(
                exists.filter { it.chainBean == null }, prepared.beans, clean) { row ->
                row.id == DataStore.selectedProxy || row.id == DataStore.currentProfile ||
                    ProcessRuntimeState.serviceState.started ||
                    com.niefigger.hub.subscription.refresh.SubscriptionDependencyPolicy.conflicts(
                        listOf(row), dependencies, groups, rules).isNotEmpty()
            }
            val plan = cleanup.plan
            // Do not retry a failed general selection with overrides from a different name match.
            val originalOverrides = if (decision.create || clean) plan.entries.map {
                it.bean.customConfigJson to it.bean.customOutboundJson
            } else emptyList()
            excluded = if (clean) decision.locals else 0
            removed = cleanup.removed
            retained = cleanup.retained.size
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
            mutation.apply(proxyGroup, plan, localChains + cleanup.retained,
                addProxy = { HubDatabase.proxyDao.addProxy(it).also(inserted::add) },
                updateProxy = { HubDatabase.proxyDao.updateProxy(it) },
                deleteProxy = { HubDatabase.proxyDao.deleteProxy(it) },
                countByGroup = { HubDatabase.proxyDao.countByGroup(it) },
            )

            UserAutoSelectStore.afterRefresh(current, inserted)
            try {
                if (!fallback && report.existing != null && decision.compatible >= 2 &&
                    defaults.effective(settings).mode != SelectionDefaults.OFF && !decision.provider) {
                    report.recovered = UserAutoSelectStore.recoverMissingGeneral(current)
                }
                if (!fallback) result = UserAutoSelectStore.reconcile(current, decision, report.recovered)
                if (clean && !decision.providerReady && result == null) {
                    report.userReplacement = UserAutoSelectStore.cleanupReplacement(current)
                }
            } catch (e: SelectionRetry) {
                plan.entries.zip(originalOverrides).forEach { (entry, original) ->
                    entry.bean.customConfigJson = original.first
                    entry.bean.customOutboundJson = original.second
                }
                throw e
            }
            refreshContext.ensureActive()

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
        // At most one retry without creation, then one without filtering if
        // an independent replacement also fails validation. Never publish rolled-back IDs.
        while (true) {
            try {
                applyRefresh()
                break
            } catch (e: SelectionRetry) {
                if (fallback && (report.failure == SelectionFailure.NO_USABLE_REPLACEMENT ||
                        e.reason != SelectionFailure.NO_USABLE_REPLACEMENT)) throw e
                report.failure = e.reason
                report.recovered = false
                fallback = true
                result = null
                mutation = SubscriptionRefreshMutation()
            }
        }
        if (DataStore.selectedProxy in mutation.deletedIds) DataStore.selectedProxy = 0L
        }
        }
        val (updatedGroup, updatedSettings) = checkNotNull(committed)
        proxyGroup.name = updatedGroup.name
        proxyGroup.subscription = updatedSettings
        return Receipt(mutation, result, excluded, decision, fallback, report, removed, retained)
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun parseRaw(text: String, fileName: String = "", onXrayChains: ((List<XrayJsonImport.ImportedChain>) -> Unit)? = null, onXrayProfiles: (() -> Unit)? = null): List<AbstractBean>? =
        SubscriptionFormatParser.parseRaw(text, fileName, onXrayChains, onXrayProfiles, allowAutoSelectDefinitions = true)

    fun clashCipher(cipher: String): String = SubscriptionClashParser.clashCipher(cipher)

    fun parseWireGuard(conf: String): List<WireGuardBean> = SubscriptionFormatParser.parseWireGuard(conf)

    fun parseJSON(json: Any, fileName: String = ""): List<AbstractBean> =
        SubscriptionJsonParser.parseJSON(json, fileName)
}
