package com.niefigger.hub.ui.connection

import org.junit.Assert.*
import org.junit.Test

class MainServicePublicationTest {
    @Test fun newBindingRejectsOldCallbacksAndSnapshots() {
        val state = MainServicePublication()
        val old = Any()
        val current = Any()
        state.attach(old)
        val first = state.begin(old)!!
        state.attach(current)
        val second = state.begin(current)!!
        assertFalse(state.owns(old))
        assertNull(state.begin(old))
        assertFalse(state.accepts(old, first))
        state.disconnected(old)
        assertTrue(state.accepts(current, second))
    }

    @Test fun repeatedConnectionReplacesSnapshot() {
        val state = MainServicePublication()
        val source = Any()
        state.attach(source)
        val first = state.begin(source)!!
        val second = state.begin(source)!!
        assertFalse(state.accepts(source, first))
        assertTrue(state.accepts(source, second))
    }

    @Test fun disconnectInvalidatesSnapshotButKeepsBindingForReconnect() {
        val state = MainServicePublication()
        val source = Any()
        state.attach(source)
        val first = state.begin(source)!!
        state.disconnected(source)
        assertTrue(state.owns(source))
        assertFalse(state.accepts(source, first))
        val second = state.begin(source)!!
        assertTrue(state.accepts(source, second))
    }

    @Test fun closeRejectsQueuedCallbacks() {
        val state = MainServicePublication()
        val source = Any()
        state.attach(source)
        val first = state.begin(source)!!
        state.close()
        assertFalse(state.owns(source))
        assertNull(state.begin(source))
        assertFalse(state.accepts(source, first))
    }

    @Test fun foreignTicketCannotPublish() {
        val state = MainServicePublication()
        val source = Any()
        state.attach(source)
        val ticket = state.begin(source)!!
        val other = MainServicePublication()
        other.attach(source)
        assertFalse(state.accepts(source, other.begin(source)!!))
        assertTrue(state.accepts(source, ticket))
    }
}
