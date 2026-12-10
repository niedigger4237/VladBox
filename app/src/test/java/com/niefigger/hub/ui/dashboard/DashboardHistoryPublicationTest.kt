package com.niefigger.hub.ui.dashboard

import org.junit.Assert.*
import org.junit.Test

class DashboardHistoryPublicationTest {
    @Test fun visibleRequestPublishesOnce() {
        val state = DashboardHistoryPublication()
        val source = Any()
        val binder = Any()
        assertNull(state.begin(source, binder, 1))
        state.start()
        assertNull(state.begin(source, binder, 0))
        val ticket = state.begin(source, binder, 1)!!
        assertTrue(state.consume(ticket, source, binder, 1, true))
        assertFalse(state.consume(ticket, source, binder, 1, true))
    }

    @Test fun stopStartRejectsPreviousVisibleRequest() {
        val state = DashboardHistoryPublication()
        val source = Any()
        val binder = Any()
        state.start()
        val old = state.begin(source, binder, 1)!!
        state.stop()
        state.start()
        val current = state.begin(source, binder, 1)!!
        assertFalse(state.consume(old, source, binder, 1, true))
        assertTrue(state.consume(current, source, binder, 1, true))
    }

    @Test fun newestRequestSupersedesPreviousRequest() {
        val state = DashboardHistoryPublication()
        val source = Any()
        val binder = Any()
        state.start()
        val old = state.begin(source, binder, 1)!!
        val current = state.begin(source, binder, 1)!!
        assertFalse(state.consume(old, source, binder, 1, true))
        assertTrue(state.consume(current, source, binder, 1, true))
    }

    @Test fun replacementBindingOrBinderRejectsSnapshot() {
        val state = DashboardHistoryPublication()
        val source = Any()
        val binder = Any()
        state.start()
        val first = state.begin(source, binder, 1)!!
        assertFalse(state.consume(first, Any(), binder, 1, true))
        val second = state.begin(source, binder, 1)!!
        assertFalse(state.consume(second, source, Any(), 1, true))
    }

    @Test fun changedSessionAndDisconnectedStateRejectSnapshot() {
        val state = DashboardHistoryPublication()
        val source = Any()
        val binder = Any()
        state.start()
        val first = state.begin(source, binder, 1)!!
        assertFalse(state.consume(first, source, binder, 2, true))
        val second = state.begin(source, binder, 1)!!
        assertFalse(state.consume(second, source, binder, 1, false))
    }

    @Test fun invalidationKeepsVisibilityButRejectsOldRequest() {
        val state = DashboardHistoryPublication()
        val source = Any()
        val binder = Any()
        state.start()
        val old = state.begin(source, binder, 1)!!
        state.invalidate()
        val current = state.begin(source, binder, 2)!!
        assertFalse(state.consume(old, source, binder, 1, true))
        assertTrue(state.consume(current, source, binder, 2, true))
    }
}
