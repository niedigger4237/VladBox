package io.nekohasekai.sagernet.database

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class RouteProfileFenceTest {
    @Test fun nestedOperationsAndFailureReleaseTheSameStableLock() {
        val dir = Files.createTempDirectory("route-fence").toFile().canonicalFile
        try {
            val path = File(dir, "routes.lock")
            val fence = RouteProfileFence(path)
            assertEquals(42, fence.withLock { fence.withLock { 42 } })
            assertTrue(runCatching { fence.withLock { error("rollback") } }.isFailure)
            assertEquals(7, RouteProfileFence(path).withLock { 7 })
            assertTrue(path.isFile)
        } finally { dir.deleteRecursively() }
    }
}
