package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.socks.SOCKSBean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfileEditorSessionTest {
    private fun row() = ProxyEntity(id = 7L, groupId = 2L, type = ProxyEntity.TYPE_SOCKS,
        socksBean = SOCKSBean().apply { initializeDefaultValues(); name = "original" })

    @Test fun sessionRetainsOriginalBaselineAndEditableRowWithoutReload() {
        val session = ProfileEditorSession(7L)
        val opened = row()
        assertSame(opened, session.resolve { assertEquals(7L, it); opened })
        session.markReady()
        opened.requireBean().name = "draft"
        assertTrue(session.canRestore(7L, 7L))
        assertSame(opened, session.resolve { error("must not reload on recreation") })
        assertTrue(session.baseline!!.matches(row()))
        assertFalse(session.baseline!!.matches(opened))
    }

    @Test fun missingRowResolutionIsNotRetriedImplicitly() {
        val session = ProfileEditorSession(7L)
        assertNull(session.resolve { null })
        assertNull(session.resolve { error("must not reload missing row") })
        assertNull(session.baseline)
    }

    @Test fun restorationRequiresReadyMatchingSessionAndCache() {
        val session = ProfileEditorSession(7L)
        assertFalse(session.canRestore(7L, 7L))
        session.markReady()
        assertTrue(session.canRestore(7L, 7L))
        assertFalse(session.canRestore(8L, 7L))
        assertFalse(session.canRestore(7L, 8L))
        assertFalse(ProfileEditorSession(7L).canRestore(7L, 7L))
    }

    @Test fun newEditorRequiresRetainedReadySessionEvenWithZeroId() {
        assertFalse(ProfileEditorSession(0L).canRestore(0L, 0L))
        val session = ProfileEditorSession(0L)
        session.markReady()
        assertTrue(session.canRestore(0L, 0L))
    }

    @Test fun pendingOrCompletedMutationCannotBeRestoredAsEditable() = runBlocking {
        val session = ProfileEditorSession(7L)
        session.markReady()
        session.saveGate.run {
            assertFalse(session.canRestore(7L, 7L))
        }
        assertFalse(session.canRestore(7L, 7L))
    }

    @Test fun failedMutationReleasesRetainedSessionForRetry() = runBlocking {
        val session = ProfileEditorSession(7L)
        session.markReady()
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching { session.saveGate.run { throw failure } }.exceptionOrNull())
        assertTrue(session.canRestore(7L, 7L))
    }
}
