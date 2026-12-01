package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootShutdownPolicyTest {
    @Test fun retryRequiresSameOwnerOrConfirmedAbsence() {
        assertTrue(RootShutdownPolicy.mayRetry(42, 42, false))
        assertTrue(RootShutdownPolicy.mayRetry(42, null, true))
        assertFalse(RootShutdownPolicy.mayRetry(42, 43, false))
        assertFalse(RootShutdownPolicy.mayRetry(42, null, false))
        assertFalse(RootShutdownPolicy.mayRetry(null, 42, false))
        assertFalse(RootShutdownPolicy.mayRetry(null, null, true))
    }

    @Test fun disabledSnapshotRemovalRequiresCleanupEvidence() {
        assertTrue(RootShutdownPolicy.mayPurgeDisabledSnapshot(false, RootCleanupEvidence.STOPPED))
        assertTrue(RootShutdownPolicy.mayPurgeDisabledSnapshot(false, RootCleanupEvidence.NO_STATE))
        assertFalse(RootShutdownPolicy.mayPurgeDisabledSnapshot(false, RootCleanupEvidence.INCOMPLETE))
        assertFalse(RootShutdownPolicy.mayPurgeDisabledSnapshot(false, RootCleanupEvidence.UNKNOWN))
        for (state in RootCleanupEvidence.values())
            assertFalse(RootShutdownPolicy.mayPurgeDisabledSnapshot(true, state))
    }
}
