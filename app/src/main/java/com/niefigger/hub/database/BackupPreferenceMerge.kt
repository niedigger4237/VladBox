package com.niefigger.hub.database

import com.niefigger.hub.Key
import com.niefigger.hub.database.preference.KeyValuePair

/** Prepare replacement preference rows before any destructive restore writes. */
internal object BackupPreferenceMerge {
    fun prepare(
        plan: BackupImportPlan,
        oldSettings: List<KeyValuePair>,
        replaceProfiles: Boolean,
        readProfiles: () -> List<ProxyEntity>,
        readGroups: () -> List<ProxyGroup>,
    ): List<KeyValuePair> {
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
            val effectiveProfiles = plan.profiles ?: readProfiles()
            val effectiveGroups = plan.groups ?: readGroups()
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
        return rows.values.toList()
    }
}
