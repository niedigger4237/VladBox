package io.nekohasekai.sagernet.bg.root

/** Never retry shutdown against a different or unverified live supervisor. */
internal object RootShutdownPolicy {
    fun mayRetry(expectedPid: Int?, currentPid: Int?, confirmedAbsent: Boolean): Boolean =
        expectedPid != null && expectedPid > 0 &&
            (confirmedAbsent || currentPid == expectedPid)

    fun mayPurgeDisabledSnapshot(enabled: Boolean, evidence: RootCleanupEvidence): Boolean =
        !enabled && evidence in listOf(RootCleanupEvidence.STOPPED, RootCleanupEvidence.NO_STATE)
}
