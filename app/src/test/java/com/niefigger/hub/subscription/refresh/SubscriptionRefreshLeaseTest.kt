package com.niefigger.hub.subscription.refresh

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class SubscriptionRefreshLeaseTest {
    @Test fun duplicateIsSkippedAndDifferentGroupsRemainIndependent() {
        val dir = Files.createTempDirectory("subscription-locks").toFile().canonicalFile
        try {
            val first = requireNotNull(SubscriptionRefreshLease.tryAcquire(dir, 1))
            first.use {
                assertNull(SubscriptionRefreshLease.tryAcquire(dir, 1))
                requireNotNull(SubscriptionRefreshLease.tryAcquire(dir, 2)).use {
                    assertNull(SubscriptionRefreshLease.tryAcquire(dir, 2))
                }
                assertNull(SubscriptionRefreshLease.tryAcquire(dir, 1))
            }
            // Retain the inode, not a stale active-owner marker.
            assertTrue(File(dir, "group-1.lock").isFile)
            requireNotNull(SubscriptionRefreshLease.tryAcquire(dir, 1)).use {
                first.close()
                assertNull(SubscriptionRefreshLease.tryAcquire(dir, 1))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun exceptionReleasesLeaseAndAllowsAnotherRefresh() {
        val dir = Files.createTempDirectory("subscription-locks").toFile().canonicalFile
        try {
            val result = runCatching {
                requireNotNull(SubscriptionRefreshLease.tryAcquire(dir, 9)).use {
                    error("simulated refresh failure")
                }
            }
            assertTrue(result.isFailure)
            requireNotNull(SubscriptionRefreshLease.tryAcquire(dir, 9)).use {
                assertNull(SubscriptionRefreshLease.tryAcquire(dir, 9))
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
