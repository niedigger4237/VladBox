package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SrsFileTransactionTest {
    @get:Rule val folder = TemporaryFolder()

    private val name = "geosite-ru.srs"
    private val source = "geosite-ru.source-url.txt"
    private val version = "geosite-ru.version.txt"
    private val names = listOf(name, source, version)

    private class SimulatedDeath : Error()

    @Test fun failedMetadataWriteRestoresOldDataAndFlags() {
        val dir = folder.newFolder()
        val flags = mutableMapOf(name to true)
        val transaction = SrsFileTransaction(dir, {}, { flags[it] == true }, { flags.putAll(it) })
        File(dir, name).writeText("old")
        File(dir, source).writeText("old-source")
        val error = runCatching {
            transaction.run(names, listOf(name)) {
                File(dir, name).writeText("new")
                File(dir, source).writeText("new-source")
                File(dir, version).writeText("new-version")
                flags[name] = false
                throw IOException("metadata failure")
            }
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("old", File(dir, name).readText())
        assertEquals("old-source", File(dir, source).readText())
        assertFalse(File(dir, version).exists())
        assertEquals(true, flags[name])
        assertFalse(File(dir, ".srs-txn-active").exists())
    }

    @Test fun processDeathRecoversDeletionAndIsIdempotent() {
        val dir = folder.newFolder()
        val flags = mutableMapOf(name to false)
        fun transaction() = SrsFileTransaction(dir, {}, { flags[it] == true }, { flags.putAll(it) })
        File(dir, name).writeText("old")
        File(dir, version).writeText("old-version")
        val failure = runCatching {
            transaction().run(names, listOf(name)) {
                File(dir, name).delete()
                File(dir, version).delete()
                flags[name] = true
                throw SimulatedDeath()
            }
        }.exceptionOrNull()
        assertTrue(failure is SimulatedDeath)
        assertTrue(File(dir, ".srs-txn-active").isDirectory)
        transaction().recover()
        transaction().recover()
        assertEquals("old", File(dir, name).readText())
        assertEquals("old-version", File(dir, version).readText())
        assertFalse(File(dir, source).exists())
        assertEquals(false, flags[name])
    }

    @Test fun completedCommitSurvivesRecovery() {
        val dir = folder.newFolder()
        val flags = mutableMapOf(name to true)
        val transaction = SrsFileTransaction(dir, {}, { flags[it] == true }, { flags.putAll(it) })
        transaction.run(names, listOf(name)) {
            File(dir, name).writeText("new")
            File(dir, source).writeText("new-source")
            flags[name] = false
        }
        transaction.recover()
        assertEquals("new", File(dir, name).readText())
        assertEquals("new-source", File(dir, source).readText())
        assertEquals(false, flags[name])
    }

    @Test fun incompleteRollbackKeepsJournalForRetry() {
        val dir = folder.newFolder()
        var refuseFlags = true
        fun transaction() = SrsFileTransaction(dir, {}, { false }, {
            if (refuseFlags) throw IOException("preferences unavailable")
        })
        File(dir, name).writeText("old")
        val failure = runCatching {
            transaction().run(names, listOf(name)) {
                File(dir, name).writeText("new")
                throw IOException("write failed")
            }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(File(dir, ".srs-txn-active").isDirectory)
        refuseFlags = false
        transaction().recover()
        assertEquals("old", File(dir, name).readText())
        assertFalse(File(dir, ".srs-txn-active").exists())
    }

    @Test fun commitSyncFailureRetainsBackupUntilDurableRecovery() {
        val dir = folder.newFolder()
        val target = File(dir, name)
        val done = File(dir, ".srs-txn-done")
        target.writeText("old")
        var failSync = true
        fun transaction() = SrsFileTransaction(dir, { synced ->
            if (synced == dir && done.exists() && failSync) throw IOException("directory sync failed")
        }, { false }, {})
        val result = runCatching {
            transaction().run(names, listOf(name)) { target.writeText("new") }
        }
        assertTrue(result.isFailure)
        assertTrue(done.isDirectory)
        assertTrue(File(done, "old-0").isFile)
        assertEquals("new", target.readText())
        assertTrue(runCatching { transaction().recover() }.isFailure)
        assertTrue(File(done, "old-0").isFile)
        failSync = false
        transaction().recover()
        assertFalse(done.exists())
        assertEquals("new", target.readText())
    }

    @Test fun metadataOnlyCommitAndRollbackPreservePayloadAndTimestamp() {
        val dir = folder.newFolder()
        val payload = File(dir, name)
        payload.writeText("original")
        val modified = payload.lastModified()
        val transaction = SrsFileTransaction(dir, {}, { error("Unexpected deletion read") },
            { error("Unexpected deletion restore") })
        val url = File(dir, source)
        val versionFile = File(dir, version)
        transaction.run(listOf(source, version), emptyList()) {
            url.writeText("source-one")
            versionFile.writeText("version-one")
        }
        assertTrue(runCatching {
            transaction.run(listOf(source, version), emptyList()) {
                url.writeText("source-two")
                versionFile.delete()
                throw IOException("metadata write failure")
            }
        }.isFailure)
        assertEquals("source-one", url.readText())
        assertEquals("version-one", versionFile.readText())
        assertEquals("original", payload.readText())
        assertEquals(modified, payload.lastModified())
        assertFalse(File(dir, ".srs-txn-active").exists())
    }
}
