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
}
