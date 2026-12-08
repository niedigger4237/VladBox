package com.niefigger.hub.ui.profile

import org.junit.Assert.*
import org.junit.Test

class ProfileEditorDirtyStateTest {
    @Test fun freshEditorResetsAndRegistersOnlyOnce() {
        val state = ProfileEditorDirtyState()
        val events = mutableListOf<String>()
        state.prepare(restored = false)
        state.viewReady(true, { events.add("reset") }, { events.add("register") })
        state.viewReady(true, { error("second reset") }, { error("second registration") })
        assertEquals(listOf("reset", "register"), events)
    }

    @Test fun recreatedActivityPreservesExistingDirtyFlag() {
        val state = ProfileEditorDirtyState()
        state.prepare(restored = true)
        var registered = false
        state.viewReady(true, { error("restored draft must not be reset") }, { registered = true })
        assertTrue(registered)
        assertTrue(state.shouldMarkDirty(false) { true })
    }

    @Test fun unrelatedCacheDoesNotResetOrRegister() {
        val state = ProfileEditorDirtyState()
        state.prepare(restored = false)
        state.viewReady(false, { error("foreign reset") }, { error("foreign registration") })
        assertFalse(state.shouldMarkDirty(false) { error("inactive listener") })
        var reset = false
        state.viewReady(true, { reset = true }, {})
        assertTrue(reset)
    }

    @Test fun listenerIgnoresDirtyKeyAndForeignCache() {
        val state = ProfileEditorDirtyState()
        state.prepare(restored = false)
        state.viewReady(true, {}, {})
        assertFalse(state.shouldMarkDirty(true) { error("dirty key must short circuit") })
        assertFalse(state.shouldMarkDirty(false) { false })
        assertTrue(state.shouldMarkDirty(false) { true })
    }

    @Test fun destructionDisablesEvenLateListenerDelivery() {
        val state = ProfileEditorDirtyState()
        state.prepare(restored = false)
        state.viewReady(true, {}, {})
        var unregisters = 0
        state.destroy {
            unregisters++
            assertFalse(state.shouldMarkDirty(false) { error("late callback") })
        }
        state.destroy { error("second unregister") }
        assertEquals(1, unregisters)
        assertFalse(state.shouldMarkDirty(false) { true })
    }
}
