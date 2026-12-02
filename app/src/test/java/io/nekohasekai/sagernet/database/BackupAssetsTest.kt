package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test

class BackupAssetsTest {
    @Test fun acceptsOnlyManagedNamesAndCompleteSrsEnvelope() {
        assertTrue(BackupAssets.validName("geosite-ru.srs"))
        assertTrue(BackupAssets.validName("custom.SRS"))
        for (name in listOf("../escape.srs", "/a.srs", "a/b.srs", "a\\b.srs", ".hidden.srs", "config.json")) {
            assertFalse(name, BackupAssets.validName(name))
        }
        val buffer = java.io.ByteArrayOutputStream()
        buffer.write(byteArrayOf(83, 82, 83, 1))
        java.util.zip.DeflaterOutputStream(buffer).use { it.write(0) }
        assertTrue(BackupAssets.validSrs(buffer.toByteArray()))
        assertFalse(BackupAssets.validSrs(byteArrayOf(83, 82, 83, 1, 0)))
        assertFalse(BackupAssets.validSrs(byteArrayOf(83, 82, 83, 0, 0)))
        assertFalse(BackupAssets.validSrs(byteArrayOf(83, 82, 83)))
    }
}
