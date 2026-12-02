package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader

class BackupImportPlanTest {
    @Test fun boundedInputRejectsOversizedFile() {
        assertEquals("abc", BackupImportPlan.readBounded(StringReader("abc"), 3))
        assertTrue(runCatching { BackupImportPlan.readBounded(StringReader("abcd"), 3) }.isFailure)
    }

    @Test fun duplicateAndInvalidPrimaryKeysFailBeforeWrites() {
        BackupImportPlan.validateIds(listOf(1L, 2L), false, "profiles")
        BackupImportPlan.validateIds(listOf(0L, 0L, 2L), true, "rules")
        for (ids in listOf(listOf(0L), listOf(-1L), listOf(2L, 2L))) {
            assertTrue(runCatching { BackupImportPlan.validateIds(ids, false, "profiles") }.isFailure)
        }
    }

    @Test fun rejectsMalformedPreferencePayloads() {
        BackupImportPlan.validateSetting(KeyValuePair("valid").put(42L))
        BackupImportPlan.validateSetting(KeyValuePair("set").put(setOf("a", "b")))
        val broken = KeyValuePair("broken").put(42L).apply { value = byteArrayOf(0) }
        assertTrue(runCatching { BackupImportPlan.validateSetting(broken) }.isFailure)
        val malformed = KeyValuePair("set").put(setOf("x")).apply {
            value = byteArrayOf(127, 127, 127, 127)
        }
        assertTrue(runCatching { BackupImportPlan.validateSetting(malformed) }.isFailure)
    }

    @Test fun strictBackupKryoRejectsTruncatedAndTrailingProfileData() {
        val profile = ProxyEntity(id = 7, groupId = 1).putBean(VMessBean().apply {
            name = "Fixture"; serverAddress = "example.org"; serverPort = 443
            initializeDefaultValues()
        })
        val bytes = KryoConverters.serialize(profile)
        assertEquals(7L, KryoConverters.deserializeBackup(ProxyEntity(), bytes).id)
        assertTrue(runCatching {
            KryoConverters.deserializeBackup(ProxyEntity(), bytes.copyOf(bytes.size - 1))
        }.isFailure)
        assertTrue(runCatching {
            KryoConverters.deserializeBackup(ProxyEntity(), bytes + byteArrayOf(0))
        }.isFailure)
        assertEquals(7L, KryoConverters.deserialize(ProxyEntity(), bytes).id)
    }
}
