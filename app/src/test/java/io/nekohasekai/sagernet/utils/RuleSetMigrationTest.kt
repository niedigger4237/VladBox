package io.nekohasekai.sagernet.utils

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RuleSetMigrationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun keepsCurrentAndCustomAssetsAndTheirMetadata() {
        val old = temp.newFolder("old")
        val external = temp.newFolder("external")
        val target = temp.newFolder("assets").canonicalFile
        File(old, "geoip-ru.srs").writeText("SRS-current")
        File(old, "geoip-ru.version.txt").writeText("Custom")
        File(old, "geoip-ru.source-url.txt").writeText("https://example.org/current")
        File(external, "geoip-ru.srs").writeText("SRS-old")
        File(external, "geoip-ru.version.txt").writeText("Old")
        File(external, "geosite-private.srs").writeText("SRS-external")
        File(old, "ca.pem").writeText("unchanged")
        File(old, "geoip-deleted.srs").writeText("SRS-deleted")
        File(old, "geoip-existing.srs").writeText("SRS-old")
        File(target, "geoip-existing.srs").writeText("SRS-new")
        File(old, "rule-set.version.txt").writeText("bundle")
        RuleSetMigration.copyMissing(listOf(old, external), target) { it == "geoip-deleted.srs" }
        assertEquals("SRS-current", File(target, "geoip-ru.srs").readText())
        assertEquals("Custom", File(target, "geoip-ru.version.txt").readText())
        assertEquals("https://example.org/current", File(target, "geoip-ru.source-url.txt").readText())
        assertEquals("SRS-external", File(target, "geosite-private.srs").readText())
        assertEquals("SRS-new", File(target, "geoip-existing.srs").readText())
        assertEquals("bundle", File(target, "rule-set.version.txt").readText())
        assertFalse(File(target, "geoip-deleted.srs").exists())
        assertFalse(File(target, "ca.pem").exists())
        assertTrue(File(old, "geoip-ru.srs").exists())
    }

    @Test fun corruptLegacyFileDoesNotBecomeInstalled() {
        val old = temp.newFolder("old")
        val target = temp.newFolder("assets").canonicalFile
        val source = File(old, "geosite-corrupt.srs")
        source.writeText("bad")
        assertTrue(runCatching {
            RuleSetMigration.copyMissing(listOf(old), target) { false }
        }.isFailure)
        assertFalse(File(target, source.name).exists())
        assertTrue(source.exists())
    }

    @Test fun retireOnlyConfirmedIdenticalCopies() {
        val old = temp.newFolder("old").canonicalFile
        val target = temp.newFolder("assets").canonicalFile
        File(old, "geoip-ru.srs").writeText("SRS-same")
        File(target, "geoip-ru.srs").writeText("SRS-same")
        File(old, "geoip-custom.srs").writeText("SRS-custom")
        File(target, "geoip-custom.srs").writeText("SRS-different")
        RuleSetMigration.retireDuplicates(old, target)
        assertTrue(File(old, "geoip-ru.srs").exists())
        File(target, ".srs-migration-v1").writeText("1")
        RuleSetMigration.retireDuplicates(old, target)
        assertFalse(File(old, "geoip-ru.srs").exists())
        assertTrue(File(old, "geoip-custom.srs").exists())
        assertEquals("SRS-same", File(target, "geoip-ru.srs").readText())
    }

    @Test fun retryNeverOverwritesAnInstalledFile() {
        val old = temp.newFolder("old")
        val target = temp.newFolder("assets").canonicalFile
        val source = File(old, "geosite-test.srs")
        source.writeText("SRS-first")
        RuleSetMigration.copyMissing(listOf(old), target) { false }
        source.writeText("SRS-second")
        RuleSetMigration.copyMissing(listOf(old), target) { false }
        assertEquals("SRS-first", File(target, source.name).readText())
    }
}
