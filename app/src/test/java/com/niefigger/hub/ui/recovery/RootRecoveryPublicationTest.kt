package com.niefigger.hub.ui.recovery

import org.junit.Assert.*
import org.junit.Test

class RootRecoveryPublicationTest {
    @Test fun onlyResumedScreenCanOwnDiscovery() {
        val state = RootRecoveryPublication()
        val source = Any()
        val binder = Any()
        assertNull(state.begin(source, binder, 1, "root"))
        state.resume()
        val ticket = state.begin(source, binder, 1, "root")!!
        assertNull(state.begin(source, binder, 1, "root"))
        assertTrue(state.accepts(ticket, source, binder, 1, "root", true))
        assertTrue(state.finish(ticket))
        assertFalse(state.finish(ticket))
    }

    @Test fun pauseRejectsOldConfirmationAfterResume() {
        val state = RootRecoveryPublication()
        val source = Any()
        val binder = Any()
        state.resume()
        val old = state.begin(source, binder, 1, "root")!!
        state.pause()
        state.resume()
        val current = state.begin(source, binder, 1, "root")!!
        assertFalse(state.accepts(old, source, binder, 1, "root", true))
        assertFalse(state.finish(old))
        assertTrue(state.accepts(current, source, binder, 1, "root", true))
    }

    @Test fun binderAndBindingMustStillMatch() {
        val state = RootRecoveryPublication()
        val source = Any()
        val binder = Any()
        state.resume()
        val ticket = state.begin(source, binder, 1, "root")!!
        assertFalse(state.accepts(ticket, Any(), binder, 1, "root", true))
        assertFalse(state.accepts(ticket, source, Any(), 1, "root", true))
        assertFalse(state.accepts(ticket, source, null, 1, "root", true))
    }

    @Test fun changedProfileModeOrServiceStateRejectsConfirmation() {
        val state = RootRecoveryPublication()
        val source = Any()
        val binder = Any()
        state.resume()
        val ticket = state.begin(source, binder, 1, "root")!!
        assertFalse(state.accepts(ticket, source, binder, 2, "root", true))
        assertFalse(state.accepts(ticket, source, binder, 1, "other-root", true))
        assertFalse(state.accepts(ticket, source, binder, 1, "root", false))
    }

    @Test fun invalidationKeepsResumeButRejectsOldDiscovery() {
        val state = RootRecoveryPublication()
        val source = Any()
        val binder = Any()
        state.resume()
        val old = state.begin(source, binder, 1, "root")!!
        state.invalidate()
        val current = state.begin(source, binder, 1, "root")!!
        assertFalse(state.finish(old))
        assertTrue(state.accepts(current, source, binder, 1, "root", true))
    }
}
