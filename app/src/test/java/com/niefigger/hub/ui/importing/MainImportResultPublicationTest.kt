package com.niefigger.hub.ui.importing

import org.junit.Assert.*
import org.junit.Test

class MainImportResultPublicationTest {
    @Test fun currentResultPublishesOnlyOnce() {
        val state = MainImportResultPublication()
        val ticket = state.begin()
        assertTrue(state.consume(ticket))
        assertFalse(state.consume(ticket))
    }

    @Test fun newerConfirmationSupersedesPreviousResult() {
        val state = MainImportResultPublication()
        val first = state.begin()
        val second = state.begin()
        assertFalse(state.consume(first))
        assertTrue(state.consume(second))
    }

    @Test fun navigationOrPauseInvalidatesResult() {
        val state = MainImportResultPublication()
        val ticket = state.begin()
        state.invalidate()
        assertFalse(state.consume(ticket))
    }

    @Test fun oldResultCannotConsumeNewResumePermission() {
        val state = MainImportResultPublication()
        val previous = state.begin()
        state.invalidate()
        val current = state.begin()
        assertFalse(state.consume(previous))
        assertTrue(state.consume(current))
    }

    @Test fun otherActivityCannotConsumePermission() {
        val state = MainImportResultPublication()
        val ticket = state.begin()
        val foreign = MainImportResultPublication().begin()
        assertFalse(state.consume(foreign))
        assertTrue(state.consume(ticket))
    }
}
