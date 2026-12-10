package com.niefigger.hub.ui.preferences

import org.junit.Assert.*
import org.junit.Test

class MainPreferencePublicationTest {
    @Test fun modeReconciliationUsesActualBinding() {
        val state = MainPreferencePublication()
        assertTrue(state.needsBinding("vpn"))
        state.noteBinding("vpn")
        assertFalse(state.needsBinding("vpn"))
        assertTrue(state.needsBinding("root"))
        state.noteBinding("root")
        assertFalse(state.needsBinding("root"))
    }

    @Test fun backgroundChangesCoalesceUntilResume() {
        val state = MainPreferencePublication()
        state.requestReload()
        state.requestReload()
        assertNull(state.takeReload())
        state.resume()
        val ticket = state.takeReload()!!
        assertNull(state.takeReload())
        assertTrue(state.consumeReload(ticket))
        assertFalse(state.consumeReload(ticket))
    }

    @Test fun newerPreferenceChangeInvalidatesPreviousAction() {
        val state = MainPreferencePublication()
        state.resume()
        state.requestReload()
        val old = state.takeReload()!!
        state.requestReload()
        val current = state.takeReload()!!
        assertFalse(state.consumeReload(old))
        assertTrue(state.consumeReload(current))
    }

    @Test fun pauseInvalidatesDisplayedAction() {
        val state = MainPreferencePublication()
        state.resume()
        state.requestReload()
        val old = state.takeReload()!!
        state.pause()
        state.resume()
        assertFalse(state.consumeReload(old))
        assertNull(state.takeReload())
    }

    @Test fun disconnectedServiceClearsPendingAndDisplayedReload() {
        val state = MainPreferencePublication()
        state.resume()
        state.requestReload()
        val old = state.takeReload()!!
        state.requestReload()
        state.clearReload()
        assertFalse(state.consumeReload(old))
        assertNull(state.takeReload())
    }

    @Test fun closedOwnerRejectsQueuedPreferenceEvents() {
        val state = MainPreferencePublication()
        state.resume()
        state.requestReload()
        val old = state.takeReload()!!
        state.close()
        state.resume()
        state.requestReload()
        assertFalse(state.consumeReload(old))
        assertNull(state.takeReload())
        assertFalse(state.needsBinding("root"))
    }
}
