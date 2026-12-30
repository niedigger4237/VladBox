package com.niefigger.hub.database

import java.util.concurrent.Callable

import com.niefigger.hub.data.route.RoutingRulePersistence
import com.niefigger.hub.data.route.RuleOrderPolicy
import android.database.sqlite.SQLiteCantOpenDatabaseException
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.R
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.aidl.TrafficData
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.serialization.applyDefaultValues
import java.io.IOException
import java.sql.SQLException
import java.util.*


object ProfileManager {

    interface Listener {
        suspend fun onAdd(profile: ProxyEntity)
        suspend fun onUpdated(data: TrafficData)
        suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean)
        suspend fun onRemoved(groupId: Long, profileId: Long)
    }

    interface RuleListener {
        suspend fun onAdd(rule: RuleEntity)
        suspend fun onUpdated(rule: RuleEntity)
        suspend fun onRemoved(ruleId: Long)
        suspend fun onCleared()
    }

    private val listeners = ArrayList<Listener>()
    private val ruleListeners = ArrayList<RuleListener>()

    suspend fun iterator(what: suspend Listener.() -> Unit) {
        synchronized(listeners) {
            listeners.toList()
        }.forEach { listener ->
            what(listener)
        }
    }

    suspend fun ruleIterator(what: suspend RuleListener.() -> Unit) {
        val ruleListeners = synchronized(ruleListeners) {
            ruleListeners.toList()
        }
        for (listener in ruleListeners) {
            what(listener)
        }
    }

    fun addListener(listener: Listener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    fun addListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.add(listener)
        }
    }

    fun removeListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.remove(listener)
        }
    }

    internal fun insertWithinTransaction(groupId: Long, bean: AbstractBean,
                                         groups: ProxyGroup.Dao, profiles: ProxyEntity.Dao): ProxyEntity {
        bean.applyDefaultValues()
        val group = requireNotNull(groups.getById(groupId))
        com.niefigger.hub.fmt.internal.AutoSelectAdmission.checkStored(bean, group)
        AutoSelectTopologyPolicy.requireChain(bean, profiles::getById)
        AutoSelectTopologyPolicy.requireGroup(group, listOf(bean), profiles::getById)
        return ProxyEntity(groupId = groupId).apply {
            putBean(bean)
            userOrder = profiles.nextOrder(groupId) ?: 1
            id = profiles.addProxy(this)
        }
    }

    suspend fun createProfile(groupId: Long, bean: AbstractBean): ProxyEntity {
        val profile = com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
            HubDatabase.instance.runInTransaction(Callable {
                insertWithinTransaction(groupId, bean, HubDatabase.groupDao, HubDatabase.proxyDao)
            })
        }
        NieFiggerHub.notifySelectorChanged(listOf(groupId), listOf(profile.id))
        iterator { onAdd(profile) }
        return profile
    }

    /** Insert chain members and resolve their actual database IDs atomically.
     * Use identity, not AbstractBean.equals (which ignores profile names).
     * Do not notify UI listeners until the transaction has committed.
     */
    suspend fun createImportedChains(
        groupId: Long, beans: List<AbstractBean>, chains: List<XrayJsonImport.ImportedChain>
    ) {
        val insertion = ImportedChainInsertion()
        com.niefigger.hub.bg.root.RootBootInputs.change {
            HubDatabase.instance.runInTransaction {
                insertion.insertAll(groupId, beans, chains,
                    readGroup = { HubDatabase.groupDao.getById(it) },
                    nextOrder = { HubDatabase.proxyDao.nextOrder(it) },
                    addProxy = { HubDatabase.proxyDao.addProxy(it) },
                )
            }
        }
        NieFiggerHub.notifySelectorChanged(listOf(groupId), insertion.created.map { it.id })
        for (entity in insertion.created) iterator { onAdd(entity) }
    }

    /** Profile editor writes retain fresh row metadata and reject stale configuration. */
    internal suspend fun saveEditedProfile(baseline: ProfileEditorPersistence.Baseline, bean: AbstractBean) {
        val (old, profile) = ProfileEditorPersistence.save(baseline, bean)
        if (ProfileConfigurationChange.configurationChanged(old, profile))
            NieFiggerHub.notifySelectorChanged(listOfNotNull(old.groupId, profile.groupId), listOf(profile.id))
        iterator { onUpdated(profile, false) }
    }

    internal suspend fun moveEditedProfile(profileId: Long, sourceGroupId: Long, targetGroupId: Long) {
        val (old, profile) = ProfileEditorPersistence.move(profileId, sourceGroupId, targetGroupId)
        NieFiggerHub.notifySelectorChanged(listOf(old.groupId, profile.groupId), listOf(profile.id))
        iterator { onUpdated(profile, false) }
    }

    /** Never write a stale provider definition back when clearing counters. */
    suspend fun clearStatistics(groupId: Long, traffic: Boolean) {
        val changed = com.niefigger.hub.bg.root.RootBootInputs.fenceTransaction {
            HubDatabase.instance.runInTransaction(Callable {
                val rows = HubDatabase.proxyDao.getByGroup(groupId).filter {
                    if (traffic) it.tx != 0L || it.rx != 0L else it.status != 0
                }
                for (row in rows) {
                    if (traffic) {
                        row.tx = 0
                        row.rx = 0
                    } else {
                        row.status = 0
                        row.ping = 0
                        row.error = null
                    }
                }
                if (rows.isNotEmpty()) HubDatabase.proxyDao.updateProxy(rows)
                rows
            })
        }
        changed.forEach { iterator { onUpdated(it, false) } }
    }

    /** Validate the complete removal set before touching any rows. */
    suspend fun deleteProfiles(ids: List<Long>, notifyListeners: Boolean = true): List<ProxyEntity> {
        return publishRemovedProfiles(ProfileRemoval.remove(ids), notifyListeners)
    }

    internal suspend fun deleteEditedProfile(groupId: Long, profileId: Long) {
        publishRemovedProfiles(ProfileRemoval.removeBound(profileId, groupId), true)
    }

    private suspend fun publishRemovedProfiles(removed: List<ProxyEntity>, notifyListeners: Boolean): List<ProxyEntity> {
        if (removed.isEmpty()) return removed
        NieFiggerHub.notifySelectorChanged(removed.map { it.groupId }.distinct(), removed.map { it.id })
        if (notifyListeners) {
            for (profile in removed) iterator { onRemoved(profile.groupId, profile.id) }
            for (groupId in removed.map { it.groupId }.distinct()) {
                if (HubDatabase.proxyDao.countByGroup(groupId) > 1) GroupManager.rearrange(groupId)
            }
        }
        return removed
    }

    suspend fun deleteProfile2(groupId: Long, profileId: Long) {
        deleteProfiles(listOf(profileId), notifyListeners = false)
    }

    suspend fun deleteProfile(groupId: Long, profileId: Long) {
        deleteProfiles(listOf(profileId))
    }

    fun getProfile(profileId: Long): ProxyEntity? {
        if (profileId == 0L) return null
        return try {
            HubDatabase.proxyDao.getById(profileId)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            null
        }
    }

    fun getProfiles(profileIds: List<Long>): List<ProxyEntity> {
        if (profileIds.isEmpty()) return listOf()
        return try {
            HubDatabase.proxyDao.getEntities(profileIds)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            listOf()
        }
    }

    // postUpdate: post to listeners, don't change the DB

    suspend fun postUpdate(profileId: Long, noTraffic: Boolean = false) {
        postUpdate(getProfile(profileId) ?: return, noTraffic)
    }

    suspend fun postUpdate(profile: ProxyEntity, noTraffic: Boolean = false) {
        iterator { onUpdated(profile, noTraffic) }
    }

    suspend fun postUpdate(data: TrafficData) {
        iterator { onUpdated(data) }
    }

    suspend fun createRule(rule: RuleEntity, post: Boolean = true, expectedProfile: String? = null): RuleEntity {
        RoutingRulePersistence.create(rule, expectedProfile)
        NieFiggerHub.notifyRoutingChanged()
        if (post) {
            ruleIterator { onAdd(rule) }
        }
        return rule
    }

    internal fun reorderRules(profileId: String, expected: List<RuleOrderPolicy.Entry>, desired: List<Long>) {
        RoutingRulePersistence.reorder(profileId, expected, desired)
    }

    suspend fun updateRule(rule: RuleEntity, expectedProfile: String? = null, expectedRule: RuleEntity? = null) {
        RoutingRulePersistence.update(rule, expectedProfile, expectedRule)
        NieFiggerHub.notifyRoutingChanged()
        ruleIterator { onUpdated(rule) }
    }

    suspend fun deleteRule(ruleId: Long, expectedProfile: String? = null, expectedRule: RuleEntity? = null) {
        RoutingRulePersistence.delete(ruleId, expectedProfile, expectedRule)
        NieFiggerHub.notifyRoutingChanged()
        ruleIterator { onRemoved(ruleId) }
    }

    suspend fun deleteRules(rules: List<RuleEntity>) {
        RoutingRulePersistence.delete(rules)
        NieFiggerHub.notifyRoutingChanged()
        ruleIterator {
            rules.forEach {
                onRemoved(it.id)
            }
        }
    }

    /** One-time replacement requested for the Default routing template. */
    fun installDefaultRouteTemplate() {
        DefaultRouteTemplate.installDefaultRouteTemplate()
    }

    /** Update existing Default Analysis rules without resetting user customizations. */
    fun migrateDefaultAnalysisDomains() {
        DefaultRouteTemplate.migrateDefaultAnalysisDomains()
    }


    suspend fun getRules(): List<RuleEntity> {
        var rules = HubDatabase.rulesDao.allRules()
        // маршрутизация по умолчанию пуста: никаких предустановленных правил

        return rules
    }

}
