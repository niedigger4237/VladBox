package com.niefigger.hub.ui.profile

import com.niefigger.hub.bg.proto.AutoSelectStatus
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutoSelectLiveProjectionTest {
    private val identity = AutoSelectLiveIdentity(42, "fixture-digest", listOf("first-secret","second-secret"), "leastLoad", "burstObservatory")
    private val available = AutoSelectStatus.Member("first-secret", "runtime-a", listOf("tcp","udp"),
        "available", 3, 1, "2026-12-12T12:00:00.123456789Z", 0, 4)
    private val expired = AutoSelectStatus.Member("second-secret", "runtime-b", listOf("tcp"),
        "expired", 0, 0, "2026-12-12T12:00:00Z", null, null)
    private val snapshot = AutoSelectStatus("leastLoad", "burstObservatory", "running",
        listOf(available, expired), listOf("runtime-a"), listOf("runtime-a"))

    @Test fun metadataRequiresSameProfileAndExactRunningDefinition() {
        fun metadata(id: Long, digest: String) = JSONObject().put("activeAutoSelect", JSONObject()
            .put("profileId", id).put("tag", "runtime-group").put("definitionDigest", digest)).toString()
        assertEquals("runtime-group", identity.groupTag(metadata(42, "fixture-digest")))
        assertNull(identity.groupTag(metadata(43, "fixture-digest")))
        assertNull(identity.groupTag(metadata(42, "other")))
        assertNull(identity.groupTag("{}"))
        assertFalse(identity.toString().contains("fixture-digest"))
    }

    @Test fun projectionPreservesZeroDelayAndNeverDisplaysRuntimeOrProviderTags() {
        val frame = requireNotNull(identity.project(snapshot))
        assertEquals(1, frame.tcpCount)
        assertEquals(1, frame.udpCount)
        assertEquals(0L, frame.members[0].delayMs)
        assertEquals(4L, frame.members[0].deviationMs)
        assertEquals(1, frame.members[0].failures)
        assertTrue(frame.members[0].tcp && frame.members[0].udp)
        assertEquals("expired", frame.members[1].state)
        assertNull(frame.members[1].delayMs)
        assertFalse(frame.toString().contains("secret"))
        assertFalse(frame.toString().contains("runtime-"))
    }

    @Test fun mismatchedMembersStrategyAndObserverRejectSnapshot() {
        assertNull(identity.project(snapshot.copy(members = snapshot.members.reversed())))
        assertNull(identity.project(snapshot.copy(strategy = "random")))
        assertNull(identity.project(snapshot.copy(observer = "none")))
    }

    @Test fun pausedAndExpiredNeverDisplayPreviousMeasurementsOrPools() {
        val paused = requireNotNull(identity.project(snapshot.copy(state = "paused")))
        assertEquals(0, paused.tcpCount)
        assertEquals(0, paused.udpCount)
        assertTrue(paused.members.all { it.delayMs == null && it.samples == 0 && !it.tcp && !it.udp })
        val stale = requireNotNull(identity.project(snapshot.copy(members = listOf(
            available.copy(state = "expired", lastCheck = "private-value"), expired))))
        assertNull(stale.members[0].delayMs)
        assertNull(stale.members[0].lastCheck)
    }
}
