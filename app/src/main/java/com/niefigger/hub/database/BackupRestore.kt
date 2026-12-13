package com.niefigger.hub.database

import com.niefigger.hub.bg.root.RootBootInputs
import com.niefigger.hub.database.preference.KeyValuePair
import com.niefigger.hub.database.preference.PublicDatabase

/** Compensating transaction for independent Room databases and the route
 * snapshot. No persistent task, no service start, and no network I/O.
 * In-process failure recovery is not a crash-durable distributed transaction.
 */
internal object BackupRestore {
    /** Preflight before stopping the service, repeated under the write fence. */
    fun validateDependencies(plan: BackupImportPlan) = RouteProfiles.withDependencyFence {
        if (plan.profiles != null || plan.routingBackup != null || plan.legacyRules != null) {
            val currentProfiles = HubDatabase.proxyDao.getAll()
            val currentRoutes = RouteProfiles.backupSnapshot()
            BackupRoutePolicy.validateReferences(plan.bindRules(currentProfiles), currentProfiles, currentRoutes)
        }
    }

    fun apply(incoming: BackupImportPlan, checkActive: () -> Unit = {}) = RouteProfiles.withDependencyFence {
        val plan = if (incoming.ruleIdentities == null) incoming else incoming.bindRules(HubDatabase.proxyDao.getAll())
        checkActive()
        BackupAssets.withLock {
        validateDependencies(plan)
        RootBootInputs.change {
            val replaceProfiles = plan.profiles != null && plan.groups != null
            val newRules = plan.routingBackup?.let { backup ->
                backup.profiles.first { it.id == backup.selected }.rules
            } ?: plan.legacyRules
            val replaceRules = newRules != null

            // Read one consistent snapshot of the selected Room tables before
            // the first destructive operation. Unselected tables are untouched.
            var oldProfiles: List<ProxyEntity>? = null
            var oldSelections = emptyList<UserAutoSelectRow>()
            var oldGroups: List<ProxyGroup>? = null
            var oldRules: List<RuleEntity>? = null
            if (replaceProfiles || replaceRules) {
                HubDatabase.instance.runInTransaction {
                    if (replaceProfiles) {
                        oldProfiles = HubDatabase.proxyDao.getAll()
                        oldGroups = HubDatabase.groupDao.allGroups()
                        oldSelections = UserAutoSelectStore.checkpoint()
                    }
                    if (replaceRules) oldRules = HubDatabase.rulesDao.allRules()
                }
            }

            val changePreferences = replaceProfiles || plan.settings != null || plan.routingBackup != null ||
                plan.legacyDnsRules != null || plan.assets != null
            val oldSettings = if (changePreferences) PublicDatabase.kvPairDao.all() else emptyList()
            val oldRoute = if (plan.routingBackup != null) RouteProfiles.storedBackupSnapshot() else null
            val oldAssets = if (plan.assets != null) BackupAssets.capture() else null
            val newSettings = if (changePreferences) {
                BackupPreferenceMerge.prepare(plan, oldSettings, replaceProfiles,
                    readProfiles = { HubDatabase.proxyDao.getAll() },
                    readGroups = { HubDatabase.groupDao.allGroups() },
                )
            } else emptyList()

            fun replaceDatabase(profiles: List<ProxyEntity>?, groups: List<ProxyGroup>?, rules: List<RuleEntity>?, undo: Boolean = false) {
                HubDatabase.instance.runInTransaction {
                    if (profiles != null && groups != null) {
                        HubDatabase.proxyDao.reset()
                        HubDatabase.groupDao.reset()
                        HubDatabase.groupDao.insert(groups)
                        val (logical, physical) = profiles.partition { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT }
                        HubDatabase.proxyDao.insert(physical)
                        if (!undo) checkActive()
                        HubDatabase.proxyDao.insert(logical)
                        UserAutoSelectStore.installCheckpoint(if (undo) oldSelections else plan.selections)
                        if (!undo) checkActive()
                    }
                    if (rules != null) {
                        HubDatabase.rulesDao.reset()
                        HubDatabase.rulesDao.insert(rules.map { it.copy() })
                    }
                }
            }

            fun replacePreferences(rows: List<KeyValuePair>) {
                PublicDatabase.instance.runInTransaction {
                    PublicDatabase.kvPairDao.reset()
                    PublicDatabase.kvPairDao.insert(rows)
                }
            }

            val steps = mutableListOf<RestoreStep>()
            if (replaceProfiles || replaceRules) steps.add(RestoreStep(
                apply = { replaceDatabase(plan.profiles, plan.groups, newRules) },
                rollback = { replaceDatabase(oldProfiles, oldGroups, oldRules, undo = true) }
            ))
            if (changePreferences) steps.add(RestoreStep(
                apply = { replacePreferences(newSettings) },
                rollback = { replacePreferences(oldSettings) }
            ))
            if (plan.routingBackup != null && oldRoute != null) steps.add(RestoreStep(
                apply = { RouteProfiles.publishStoredBackup(plan.routingBackup) },
                rollback = { RouteProfiles.publishStoredBackup(oldRoute) }
            ))
            if (plan.assets != null && oldAssets != null) steps.add(RestoreStep(
                apply = { BackupAssets.replace(plan.assets) },
                rollback = { BackupAssets.replace(oldAssets) }
            ))
            RestoreTransaction.run(steps, checkActive)
        }
        }
    }
}

internal class RestoreStep(val apply: () -> Unit, val rollback: () -> Unit)

internal object RestoreTransaction {
    fun run(steps: List<RestoreStep>, checkActive: () -> Unit = {}) {
        val attempted = mutableListOf<RestoreStep>()
        try {
            for (step in steps) {
                checkActive()
                attempted.add(step)
                step.apply()
                checkActive()
            }
        } catch (failure: Exception) {
            var rollbackFailed = false
            // Include the failing step: a file write can fail after publishing.
            for (step in attempted.asReversed()) {
                try {
                    step.rollback()
                } catch (rollback: Exception) {
                    rollbackFailed = true
                    if (rollback !== failure) failure.addSuppressed(rollback)
                }
            }
            if (rollbackFailed) throw IllegalStateException(
                "Backup restore failed and rollback was incomplete; do not reconnect until data is checked", failure)
            if (failure is java.util.concurrent.CancellationException) throw failure
            throw IllegalStateException("Backup restore failed; previous data restored", failure)
        }
    }
}
