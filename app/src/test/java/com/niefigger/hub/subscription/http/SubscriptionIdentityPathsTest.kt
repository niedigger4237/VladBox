package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.RouteProfileFence
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class SubscriptionIdentityPathsTest {
    @Test fun trustedParentAliasUsesSameDirectoryAndLock() {
        val root = Files.createTempDirectory("identity-paths").toFile()
        try {
            val real = root.resolve("real").apply { mkdir() }
            val alias = root.resolve("alias")
            Files.createSymbolicLink(alias.toPath(), real.toPath())
            val paths = SubscriptionIdentityPaths(alias)
            assertEquals(SubscriptionIdentityPaths(real).directory, paths.directory)
            assertEquals(SubscriptionIdentityPaths(real).lockFile, paths.lockFile)
            assertEquals(7, RouteProfileFence(paths.lockFile).withLock { 7 })
        } finally {
            root.resolve("alias").delete()
            root.deleteRecursively()
        }
    }

    @Test fun unexpectedChildAliasIsRejected() {
        val root = Files.createTempDirectory("identity-paths").toFile()
        try {
            val real = root.resolve("other").apply { mkdir() }
            val alias = root.resolve("subscription-identity-v1")
            Files.createSymbolicLink(alias.toPath(), real.toPath())
            assertTrue(runCatching { SubscriptionIdentityPaths(root).directory }.isFailure)
        } finally {
            root.resolve("subscription-identity-v1").delete()
            root.deleteRecursively()
        }
    }
}
