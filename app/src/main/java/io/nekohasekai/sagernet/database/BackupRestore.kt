package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.bg.root.RootBootInputs
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.database.preference.PublicDatabase

/** Compensating transaction for independent Room databases and the route
 * snapshot. No persistent task, no service start, and no network I/O.
 * In-process failure recovery is not a crash-durable distributed transaction.
 */
internal object BackupRestore {
    /** Preflight before stopping the service, repeated under the write fence. */
    fun validateDependencies(plan: BackupImportPlan) = RouteProfiles.withDependencyFence {
        if (plan.profiles != null || plan.routingBackup != null || plan.legacyRules != null) {
            val currentProfiles = SagerDatabase.proxyDao.getAll()
            val currentRoutes = RouteProfiles.backupSnapshot()
            BackupRoutePolicy.validateReferences(plan, currentProfiles, currentRoutes)
        }
    }

    fun apply(plan: BackupImportPlan) = RouteProfiles.withDependencyFence {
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
            var oldGroups: List<ProxyGroup>? = null
            var oldRules: List<RuleEntity>? = null
            if (replaceProfiles || replaceRules) {
                SagerDatabase.instance.runInTransaction {
                    if (replaceProfiles) {
                        oldProfiles = SagerDatabase.proxyDao.getAll()
                        oldGroups = SagerDatabase.groupDao.allGroups()
                    }
                    if (replaceRules) oldRules = SagerDatabase.rulesDao.allRules()
                }
            }

            val changePreferences = replaceProfiles || plan.settings != null || plan.routingBackup != null ||
                plan.legacyDnsRules != null || plan.assets != null
            val oldSettings = if (changePreferences) PublicDatabase.kvPairDao.all() else emptyList()
            val oldRoute = if (plan.routingBackup != null) RouteProfiles.storedBackupSnapshot() else null
            val oldAssets = if (plan.assets != null) BackupAssets.capture() else null
            val newSettings = if (changePreferences) {
                val rows = (plan.settings ?: oldSettings).associateBy { it.key }.toMutableMap()
                BackupRuntimePolicy.sanitize(rows, oldSettings, plan.settings != null)
                BackupRoutePolicy.preserveUnselectedRouteSettings(
                    rows, oldSettings, plan.routingBackup != null || plan.legacyRules != null,
                    plan.legacyDnsRules != null || plan.routingBackup != null
                )
                fun put(key: String, value: String) {
                    rows[key] = KeyValuePair(key).put(value)
                }
                if (plan.routingBackup != null) {
                    val active = plan.routingBackup.profiles.first { it.id == plan.routingBackup.selected }
                    put(Key.ROUTE_FINAL, active.routeFinal)
                    put(Key.DNS_MAIN, active.dnsMain)
                    put("activeDnsRulesV1", active.dnsRulesJson ?: "[]")
                } else if (plan.legacyDnsRules != null) {
                    put("activeDnsRulesV1", plan.legacyDnsRules)
                }
                if (replaceProfiles || plan.settings != null) {
                    // Runtime confirmation must never be restored from a file.
                    rows[Key.PROFILE_CURRENT] = KeyValuePair(Key.PROFILE_CURRENT).put(0L)
                    val effectiveProfiles = plan.profiles ?: SagerDatabase.proxyDao.getAll()
                    val effectiveGroups = plan.groups ?: SagerDatabase.groupDao.allGroups()
                    val profileIds = effectiveProfiles.mapTo(hashSetOf()) { it.id }
                    val groupIds = effectiveGroups.mapTo(hashSetOf()) { it.id }
                    val selected = rows[Key.PROFILE_ID]?.long ?: 0L
                    // A profiles-only import may come from another device
                    // with reused numeric IDs; never retain a stale selection.
                    if (!replaceProfiles && plan.settings != null) {
                        // Settings alone must not select a different server by numeric ID.
                        val previous = oldSettings.firstOrNull { it.key == Key.PROFILE_ID }?.long ?: 0L
                        rows[Key.PROFILE_ID] = KeyValuePair(Key.PROFILE_ID)
                            .put(previous.takeIf { it in profileIds } ?: 0L)
                        val previousGroup = oldSettings.firstOrNull { it.key == Key.PROFILE_GROUP }?.long
                        rows[Key.PROFILE_GROUP] = KeyValuePair(Key.PROFILE_GROUP)
                            .put(previousGroup?.takeIf { it in groupIds } ?: (effectiveGroups.firstOrNull()?.id ?: -1L))
                    } else if ((replaceProfiles && plan.settings == null) || selected !in profileIds)
                        rows[Key.PROFILE_ID] = KeyValuePair(Key.PROFILE_ID).put(0L)
                    val selectedGroup = rows[Key.PROFILE_GROUP]?.long
                    if ((replaceProfiles && plan.settings == null) || selectedGroup !in groupIds)
                        rows[Key.PROFILE_GROUP] = KeyValuePair(Key.PROFILE_GROUP)
                            .put(effectiveGroups.firstOrNull()?.id ?: -1L)
                }
                plan.assets?.let {
                    put(Key.RULES_PROVIDER, it.provider.toString())
                    put("geoipSrsSource", it.geoipSource)
                    put("geositeSrsSource", it.geositeSource)
                }
                rows.values.toList()
            } else emptyList()

            fun replaceDatabase(profiles: List<ProxyEntity>?, groups: List<ProxyGroup>?, rules: List<RuleEntity>?) {
                SagerDatabase.instance.runInTransaction {
                    if (profiles != null && groups != null) {
                        SagerDatabase.proxyDao.reset()
                        SagerDatabase.groupDao.reset()
                        SagerDatabase.groupDao.insert(groups)
                        SagerDatabase.proxyDao.insert(profiles)
                    }
                    if (rules != null) {
                        SagerDatabase.rulesDao.reset()
                        SagerDatabase.rulesDao.insert(rules.map { it.copy() })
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
                rollback = { replaceDatabase(oldProfiles, oldGroups, oldRules) }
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
            RestoreTransaction.run(steps)
        }
        }
    }
}

internal class RestoreStep(val apply: () -> Unit, val rollback: () -> Unit)

internal object RestoreTransaction {
    fun run(steps: List<RestoreStep>) {
        val attempted = mutableListOf<RestoreStep>()
        try {
            for (step in steps) {
                attempted.add(step)
                step.apply()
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
            throw IllegalStateException("Backup restore failed; previous data restored", failure)
        }
    }
}
