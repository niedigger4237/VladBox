package com.niefigger.hub.ui.assets

import org.junit.Assert.*
import org.junit.Test

class AssetOperationAdmissionTest {
    @Test fun exclusiveOperationBlocksAllOtherOperations() {
        val state = AssetOperationAdmission()
        val ticket = state.beginExclusive()!!
        assertTrue(state.busy)
        assertTrue(state.exclusiveActive)
        assertNull(state.beginExclusive())
        assertNull(state.beginFile("a.srs"))
        assertTrue(state.finish(ticket))
        assertFalse(state.busy)
        assertNotNull(state.beginFile("a.srs"))
    }

    @Test fun distinctFilesCanUpdateConcurrentlyButBlockExclusiveOperation() {
        val state = AssetOperationAdmission()
        val a = state.beginFile("a.srs")!!
        val b = state.beginFile("b.srs")!!
        assertNull(state.beginFile("a.srs"))
        assertTrue(state.isUpdating("a.srs"))
        assertTrue(state.isUpdating("b.srs"))
        assertFalse(state.exclusiveActive)
        assertNull(state.beginExclusive())
        assertTrue(state.finish(a))
        assertFalse(state.isUpdating("a.srs"))
        assertNull(state.beginExclusive())
        assertTrue(state.finish(b))
        assertNotNull(state.beginExclusive())
    }

    @Test fun staleCompletionCannotReleaseNewFileOrExclusiveRequest() {
        val state = AssetOperationAdmission()
        val a = state.beginFile("a.srs")!!
        assertTrue(state.finish(a))
        val b = state.beginFile("a.srs")!!
        assertFalse(state.finish(a))
        assertTrue(state.isUpdating("a.srs"))
        assertTrue(state.finish(b))
        val first = state.beginExclusive()!!
        assertTrue(state.finish(first))
        val next = state.beginExclusive()!!
        assertFalse(state.finish(first))
        assertTrue(state.exclusiveActive)
        assertTrue(state.finish(next))
    }

    @Test fun anotherScreenCannotReleaseAnOwnedTicket() {
        val first = AssetOperationAdmission()
        val second = AssetOperationAdmission()
        val a = first.beginFile("a.srs")!!
        val b = second.beginFile("a.srs")!!
        assertFalse(first.finish(b))
        assertTrue(first.isUpdating("a.srs"))
        assertTrue(first.finish(a))
        assertTrue(second.isUpdating("a.srs"))
    }
}
