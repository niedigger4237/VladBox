package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProxyEntity
import org.junit.Assert.*
import org.junit.Test

class ChainEditorStateTest {
    private fun profile(id: Long) = ProxyEntity(id = id)

    @Test fun loadRetainsDuplicatesAndMissingReferences() {
        val state = ChainEditorState()
        val p = profile(7)
        state.load(listOf(7L, 9L, 7L), mapOf(7L to p))
        assertEquals(listOf(7L, 7L), state.profiles.map { it.profile.id })
        assertNotEquals(state.profiles[0].key, state.profiles[1].key)
        assertEquals(listOf(9L), state.missingIds)
        assertTrue(runCatching { state.idsForSave() }.isFailure)
        assertTrue(state.discardMissing())
        assertEquals(listOf(7L, 7L), state.idsForSave())
    }

    @Test fun repeatedLoadCannotOverwriteEditedDraft() {
        val state = ChainEditorState()
        state.load(listOf(1L, 2L), mapOf(1L to profile(1), 2L to profile(2)))
        assertTrue(state.move(0, 1))
        state.load(listOf(1L), mapOf(1L to profile(1)))
        assertEquals(listOf(2L, 1L), state.idsForSave())
    }

    @Test fun replacementTargetsOccurrenceAfterReorder() {
        val state = ChainEditorState()
        state.load(listOf(1L, 1L, 2L), mapOf(1L to profile(1), 2L to profile(2)))
        val pick = state.beginPick(0)!!
        assertNull(state.beginPick(-1))
        assertTrue(state.move(0, 2))
        assertTrue(state.applyPick(pick, profile(3)))
        assertEquals(listOf(1L, 2L, 3L), state.idsForSave())
        assertFalse(state.applyPick(pick, profile(4)))
    }

    @Test fun removedReplacementDoesNotBecomeAnAdd() {
        val state = ChainEditorState()
        state.load(listOf(1L, 2L), mapOf(1L to profile(1), 2L to profile(2)))
        val pick = state.beginPick(0)!!
        assertTrue(state.remove(0))
        assertFalse(state.applyPick(pick, profile(3)))
        assertEquals(listOf(2L), state.idsForSave())
        assertNull(state.currentPick())
    }

    @Test fun undoRetainsKeyAndCancelledPickCannotApply() {
        val state = ChainEditorState()
        state.load(listOf(1L), mapOf(1L to profile(1)))
        val entry = state.profiles.single()
        assertTrue(state.remove(0))
        assertTrue(state.restore(0, entry))
        assertFalse(state.restore(0, entry))
        val cancelled = state.beginPick(-1)!!
        state.cancelPick(cancelled)
        val next = state.beginPick(-1)!!
        assertFalse(state.applyPick(cancelled, profile(2)))
        assertTrue(state.applyPick(next, profile(2)))
        assertEquals(listOf(1L, 2L), state.idsForSave())
        assertEquals(entry.key, state.profiles.first().key)
    }

    @Test fun retainedSessionOwnsDraftAndPendingPicker() {
        val session = ProfileEditorSession(7L)
        session.markReady()
        val state = session.chainState
        assertNull(state.beginPick(-1))
        state.load(emptyList(), emptyMap())
        assertTrue(runCatching { state.idsForSave() }.isFailure)
        val pick = state.beginPick(-1)!!
        assertTrue(session.canRestore(7L, 7L))
        assertSame(state, session.chainState)
        assertSame(pick, session.chainState.currentPick())
        assertTrue(session.chainState.applyPick(pick, profile(9)))
        assertEquals(listOf(9L), state.idsForSave())
    }
}
