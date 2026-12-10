package com.niefigger.hub.ui.profile

import org.junit.Assert.*
import org.junit.Test

class CustomConfigEditorStateTest {
    @Test fun initialDraftAndIndependentMetadataChanges() {
        val state = CustomConfigEditorState("profile", false, "{}")
        assertEquals(CustomConfigEditorState.Draft("profile", false, "{}"), state.draft)
        assertFalse(state.rename("profile"))
        assertFalse(state.setOutbound(false))
        assertTrue(state.rename("edited"))
        assertTrue(state.setOutbound(true))
        assertEquals(CustomConfigEditorState.Draft("edited", true, "{}"), state.draft)
        assertFalse(state.canUndo)
        assertFalse(state.canRedo)
    }

    @Test fun jsonUndoRedoDoesNotRestoreOldNameOrMode() {
        val state = CustomConfigEditorState("profile", false, "{}")
        assertTrue(state.updateJson("{"))
        assertTrue(state.updateJson("new"))
        state.rename("edited")
        state.setOutbound(true)
        assertTrue(state.undo())
        assertEquals(CustomConfigEditorState.Draft("edited", true, "{"), state.draft)
        assertTrue(state.undo())
        assertEquals("{}", state.draft.json)
        assertFalse(state.undo())
        assertTrue(state.redo())
        assertTrue(state.redo())
        assertEquals("new", state.draft.json)
        assertFalse(state.redo())
    }

    @Test fun noOpDoesNotEraseRedoButNewEditDoes() {
        val state = CustomConfigEditorState("", false, "a")
        state.updateJson("b")
        state.undo()
        assertFalse(state.updateJson("a"))
        assertTrue(state.canRedo)
        assertTrue(state.updateJson("c"))
        assertFalse(state.canRedo)
        assertTrue(state.undo())
        assertEquals("a", state.draft.json)
    }

    @Test fun historyIsBoundedToFiftyEntries() {
        val state = CustomConfigEditorState("", false, "0")
        for (i in 1..60) state.updateJson(i.toString())
        repeat(50) { assertTrue(state.undo()) }
        assertEquals("10", state.draft.json)
        assertFalse(state.undo())
        repeat(50) { assertTrue(state.redo()) }
        assertEquals("60", state.draft.json)
        assertFalse(state.redo())
    }

    @Test fun retainedSessionPreservesDraftAndBothHistories() {
        val session = ProfileEditorSession(7L)
        val state = CustomConfigEditorState("name", false, "{}")
        session.customConfigState = state
        session.markReady()
        state.updateJson("first")
        state.updateJson("second")
        state.undo()
        state.setOutbound(true)
        assertTrue(session.canRestore(7L, 7L))
        val restored = session.customConfigState!!
        assertSame(state, restored)
        assertEquals("first", restored.draft.json)
        assertTrue(restored.canUndo)
        assertTrue(restored.canRedo)
        restored.redo()
        assertEquals(CustomConfigEditorState.Draft("name", true, "second"), restored.draft)
        assertNull(ProfileEditorSession(7L).customConfigState)
    }

    @Test fun invalidAndBlankTextAreRetainedExactlyForUiValidation() {
        val state = CustomConfigEditorState("", true, "{}")
        assertTrue(state.updateJson(""))
        assertTrue(state.updateJson("{broken"))
        assertEquals("{broken", state.draft.json)
        state.undo()
        assertEquals("", state.draft.json)
        state.undo()
        assertEquals("{}", state.draft.json)
    }
}
