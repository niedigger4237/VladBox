package com.niefigger.hub.ui.profile

import com.niefigger.hub.fmt.wireguard.WireGuardBean
import org.junit.Assert.*
import org.junit.Test

class WireGuardFileEditStateTest {
    @Test fun onePendingDocumentRequestPerSession() {
        val state = WireGuardFileEditState()
        val picker = state.beginImport()!!
        assertNull(state.beginImport())
        assertNull(state.beginExport("wireguard.conf", "fixture"))
        assertTrue(state.consume(picker))
        assertNotNull(state.beginExport("wireguard.conf", "fixture"))
    }

    @Test fun importPreviewRetainsBeanAndWarningsUntilConfirmation() {
        val state = WireGuardFileEditState()
        val picker = state.beginImport()!!
        val warnings = mutableListOf("warning")
        val bean = WireGuardBean().apply { initializeDefaultValues(); name = "fixture" }
        val preview = state.preview(picker, bean, warnings)!!
        warnings.clear()
        assertSame(bean, preview.bean)
        assertEquals(listOf("warning"), preview.warnings)
        assertFalse(state.consume(picker))
        assertSame(preview, state.pending)
        assertTrue(state.consume(preview))
        assertFalse(state.consume(preview))
    }

    @Test fun cancelledImportCannotReplaceNewRequest() {
        val state = WireGuardFileEditState()
        val old = state.beginImport()!!
        state.consume(old)
        val next = state.beginImport()!!
        assertNull(state.preview(old, WireGuardBean(), emptyList()))
        assertSame(next, state.pending)
    }

    @Test fun exportRetainsOriginalTextAndSuggestedFileName() {
        val state = WireGuardFileEditState()
        val export = state.beginExport("amneziawg.conf", "original fixture")!!
        assertEquals("amneziawg.conf", export.fileName)
        assertEquals("original fixture", export.text)
        assertNull(state.beginExport("wireguard.conf", "new fixture"))
        assertTrue(state.consume(export))
        assertFalse(state.consume(export))
    }

    @Test fun retainedSessionKeepsPendingPreviewAndFreshSessionDoesNot() {
        val session = ProfileEditorSession(7L)
        session.markReady()
        val state = session.wireGuardFiles
        val preview = state.preview(state.beginImport()!!, WireGuardBean(), emptyList())!!
        assertTrue(session.canRestore(7L, 7L))
        assertSame(preview, session.wireGuardFiles.pending)
        assertNull(ProfileEditorSession(7L).wireGuardFiles.pending)
    }
}
