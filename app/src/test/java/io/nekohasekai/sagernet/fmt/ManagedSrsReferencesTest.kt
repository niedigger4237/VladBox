package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ManagedSrsReferencesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun config(file: File, type: String = "local") = JsonObject().apply {
        add("route", JsonObject().apply {
            add("rule_set", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("type", type)
                    addProperty("tag", "geosite:test")
                    addProperty("path", file.absolutePath)
                })
            })
        })
    }

    @Test fun missingAndUnsupportedManagedFilesFailBeforeCoreStartup() {
        val dir = folder.newFolder().canonicalFile
        val file = File(dir, "geosite-test.srs")
        assertTrue(runCatching { ManagedSrsReferences.check(config(file), dir) }.isFailure)
        file.writeBytes(byteArrayOf(83,82,83,6,0))
        assertTrue(runCatching { ManagedSrsReferences.check(config(file), dir) }.isFailure)
        file.writeBytes(byteArrayOf(83,82,83,5,0))
        ManagedSrsReferences.check(config(file), dir)
    }

    @Test fun externalAndRemoteRuleSetsRemainCoreOwned() {
        val dir = folder.newFolder().canonicalFile
        ManagedSrsReferences.check(config(File(dir, "missing.srs"), "remote"), dir)
        ManagedSrsReferences.check(config(File(folder.newFolder(), "external.srs")), dir)
    }
}
