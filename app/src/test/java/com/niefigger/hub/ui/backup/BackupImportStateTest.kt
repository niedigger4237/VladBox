package com.niefigger.hub.ui.backup

import org.junit.Assert.*
import org.junit.Test

class BackupImportStateTest {
    @Test fun pickerReadingAndConfirmationAreSingleAdmission() {
        val state = BackupImportState()
        val ticket = state.begin()!!
        assertTrue(state.busy)
        assertNull(state.begin())
        assertSame(ticket, state.receive())
        assertNull(state.receive())
        assertTrue(state.ready(ticket))
        assertFalse(state.ready(ticket))
        assertTrue(state.confirm(ticket))
        assertFalse(state.confirm(ticket))
        assertFalse(state.cancel(ticket))
        assertTrue(state.finish(ticket))
        assertFalse(state.busy)
    }

    @Test fun detachBeforeConfirmationInvalidatesOldReadAndDialog() {
        val state = BackupImportState()
        val first = state.begin()!!
        state.receive()
        state.detachView()
        assertFalse(state.ready(first))
        val second = state.begin()!!
        state.receive()
        assertTrue(state.ready(second))
        state.detachView()
        assertFalse(state.confirm(second))
        assertFalse(state.busy)
    }

    @Test fun detachKeepsPickerReservedUntilResultCanBeDiscarded() {
        val state = BackupImportState()
        val ticket = state.begin()!!
        state.detachView()
        assertNull(state.begin())
        assertSame(ticket, state.receive())
        assertTrue(state.cancel(ticket))
        assertNotNull(state.begin())
    }

    @Test fun admittedRestoreSurvivesViewAndFragmentDestruction() {
        val state = BackupImportState()
        val ticket = state.begin()!!
        state.receive()
        state.ready(ticket)
        state.confirm(ticket)
        state.detachView()
        state.close()
        assertTrue(state.busy)
        assertFalse(state.cancel(ticket))
        assertNull(state.begin())
        assertTrue(state.finish(ticket))
        assertFalse(state.busy)
    }

    @Test fun staleCompletionCannotReleaseAnotherImport() {
        val state = BackupImportState()
        val old = state.begin()!!
        state.cancel(old)
        val next = state.begin()!!
        assertFalse(state.cancel(old))
        assertFalse(state.finish(old))
        assertSame(next, state.receive())
        assertFalse(state.ready(old))
        assertTrue(state.ready(next))
    }
}
