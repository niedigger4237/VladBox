package com.niefigger.hub.ui.backup

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class BackupExportStateTest {
    @Test fun pickerAndWriterRemainBusyUntilCompletion() {
        val state = BackupExportState()
        val ticket = state.begin()!!
        val file = File("fixture.json")
        assertTrue(state.busy)
        assertNull(state.begin())
        assertTrue(state.awaitDestination(ticket, file))
        assertFalse(state.finish(ticket))
        assertNull(state.begin())
        val destination = state.takeDestination()!!
        assertSame(ticket, destination.ticket)
        assertSame(file, destination.file)
        assertNull(state.takeDestination())
        assertTrue(state.busy)
        assertNull(state.begin())
        assertFalse(state.awaitDestination(ticket, file))
        assertTrue(state.finish(ticket))
        assertFalse(state.busy)
    }

    @Test fun cancellationOrFailedPickerLaunchReleasesOnlyItsTicket() {
        val state = BackupExportState()
        val ticket = state.begin()!!
        state.awaitDestination(ticket, File("cancel.json"))
        state.takeDestination()
        assertTrue(state.finish(ticket))
        val next = state.begin()!!
        assertFalse(state.finish(ticket))
        assertFalse(state.awaitDestination(ticket, File("stale.json")))
        assertTrue(state.owns(next))
    }

    @Test fun destructionReturnsPendingFileExactlyOnce() {
        val state = BackupExportState()
        val ticket = state.begin()!!
        val file = File("pending.json")
        state.awaitDestination(ticket, file)
        assertSame(file, state.close())
        assertNull(state.close())
        assertNull(state.takeDestination())
        assertNull(state.begin())
        assertFalse(state.owns(ticket))
        assertFalse(state.busy)
    }

    @Test fun destructionDoesNotDeleteWriterOwnedFile() {
        val state = BackupExportState()
        val ticket = state.begin()!!
        val file = File("writing.json")
        state.awaitDestination(ticket, file)
        val destination = state.takeDestination()!!
        assertNull(state.close())
        assertSame(file, destination.file)
        assertFalse(state.finish(ticket))
    }

    @Test fun closingDuringPreparationRejectsHandoffAndShareFinishesNormally() {
        val state = BackupExportState()
        val share = state.begin()!!
        assertTrue(state.finish(share))
        val preparing = state.begin()!!
        assertNull(state.close())
        assertFalse(state.awaitDestination(preparing, File("late.json")))
        assertFalse(state.finish(preparing))
    }
}
