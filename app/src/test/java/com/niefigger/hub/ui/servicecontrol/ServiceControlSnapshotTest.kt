package com.niefigger.hub.ui.servicecontrol

import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.root.RootHealth
import org.junit.Assert.*
import org.junit.Test

class ServiceControlSnapshotTest {
    @Test fun decodesWaitingWithoutConflatingItWithStopped() {
        val raw = longArrayOf(BaseService.State.Waiting.ordinal.toLong(), RootHealth.INACTIVE.ordinal.toLong(), 123L)
        val state = ServiceControlSnapshot.decode(raw)
        assertEquals(ServiceControlSnapshot(BaseService.State.Waiting, RootHealth.INACTIVE, 123L), state)
    }

    @Test fun rejectsInvalidSnapshot() {
        assertNull(ServiceControlSnapshot.decode(longArrayOf()))
        assertNull(ServiceControlSnapshot.decode(longArrayOf(Long.MAX_VALUE, 0L, 1L)))
        assertNull(ServiceControlSnapshot.decode(longArrayOf(0L, -1L, 1L)))
        assertNull(ServiceControlSnapshot.decode(longArrayOf(0L, 0L, 0L)))
    }
}
