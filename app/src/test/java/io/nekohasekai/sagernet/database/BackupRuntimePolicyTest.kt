package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import org.junit.Assert.*
import org.junit.Test

class BackupRuntimePolicyTest {
    @Test fun backupCannotGrantBootConsentOrRestoreLiveProfile() {
        val old = listOf(KeyValuePair("startOnBoot").put(false))
        val rows = mutableMapOf("startOnBoot" to KeyValuePair("startOnBoot").put(true),
            Key.PERSIST_ACROSS_REBOOT to KeyValuePair(Key.PERSIST_ACROSS_REBOOT).put(true),
            Key.PROFILE_CURRENT to KeyValuePair(Key.PROFILE_CURRENT).put(42L))
        BackupRuntimePolicy.sanitize(rows, old, true)
        assertEquals(false, rows["startOnBoot"]?.boolean)
        assertNull(rows[Key.PERSIST_ACROSS_REBOOT])
        assertEquals(0L, rows[Key.PROFILE_CURRENT]?.long)
    }

    @Test fun keepsLocalOptInAndRotatesImportedCacheGeneration() {
        val old = listOf(KeyValuePair("startOnBoot").put(true))
        val rows = mutableMapOf(Key.DNS_CACHE_GENERATION to KeyValuePair(Key.DNS_CACHE_GENERATION).put("old"))
        BackupRuntimePolicy.sanitize(rows, old, true)
        assertEquals(true, rows["startOnBoot"]?.boolean)
        assertNotEquals("old", rows[Key.DNS_CACHE_GENERATION]?.string)
        assertFalse(BackupRuntimePolicy.exportable("startOnBoot"))
        assertFalse(BackupRuntimePolicy.exportable(Key.PROFILE_CURRENT))
        assertTrue(BackupRuntimePolicy.exportable("scEnabled"))
    }

    @Test fun validatesServiceMode() {
        BackupRuntimePolicy.validate(listOf(KeyValuePair(Key.SERVICE_MODE).put(Key.MODE_ROOT_BPF2SOCKS)))
        assertTrue(runCatching {
            BackupRuntimePolicy.validate(listOf(KeyValuePair(Key.SERVICE_MODE).put("unknown")))
        }.isFailure)
    }

    @Test fun retiredDnsSettingsCannotBeRestoredOrExported() {
        val retired = listOf(Key.DNS_ENGINE_MODE, "domain_strategy_for_direct", "domain_strategy_for_remote")
        val rows = retired.associateWith { KeyValuePair(it).put("legacy") }.toMutableMap()
        rows[Key.DNS_GLOBAL_STRATEGY] = KeyValuePair(Key.DNS_GLOBAL_STRATEGY).put("prefer_ipv4")
        rows[Key.DNS_MAIN] = KeyValuePair(Key.DNS_MAIN).put("remote")
        rows["domain_strategy_for_server"] = KeyValuePair("domain_strategy_for_server").put("prefer_ipv6")
        val previous = rows.values.toList()
        BackupRuntimePolicy.sanitize(rows, previous, true)
        for (key in retired) {
            assertFalse(BackupRuntimePolicy.exportable(key))
            assertFalse(rows.containsKey(key))
        }
        assertEquals("prefer_ipv4", rows[Key.DNS_GLOBAL_STRATEGY]?.string)
        assertEquals("remote", rows[Key.DNS_MAIN]?.string)
        assertEquals("prefer_ipv6", rows["domain_strategy_for_server"]?.string)
    }

}
