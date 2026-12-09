package com.niefigger.hub.ui.servicecontrol

import org.junit.Assert.*
import org.junit.Test

class ServiceControlPublicationTest {
    @Test fun bindingIsExclusiveAndLiveNeedsConnection() {
        val state = ServiceControlPublication()
        val binding = state.attach()!!
        assertNull(state.attach())
        assertFalse(state.acceptsLive(binding))
        val request = state.connected(binding)!!
        assertTrue(state.acceptsLive(binding))
        assertTrue(state.acceptsSnapshot(binding, request))
    }

    @Test fun reconnectInvalidatesPreviousRequest() {
        val state = ServiceControlPublication()
        val binding = state.attach()!!
        val first = state.connected(binding)!!
        assertTrue(state.disconnected(binding))
        assertFalse(state.acceptsLive(binding))
        assertFalse(state.acceptsSnapshot(binding, first))
        val second = state.connected(binding)!!
        assertFalse(state.acceptsSnapshot(binding, first))
        assertTrue(state.acceptsSnapshot(binding, second))
    }

    @Test fun replacementConnectionRejectsOldBindingCallbacks() {
        val state = ServiceControlPublication()
        val old = state.attach()!!
        val first = state.connected(old)!!
        state.detach()
        val current = state.attach()!!
        val second = state.connected(current)!!
        assertNull(state.connected(old))
        assertFalse(state.disconnected(old))
        assertFalse(state.acceptsLive(old))
        assertFalse(state.acceptsSnapshot(old, first))
        assertTrue(state.acceptsSnapshot(current, second))
    }

    @Test fun repeatedConnectedReplacesTicketWithoutDetaching() {
        val state = ServiceControlPublication()
        val binding = state.attach()!!
        val first = state.connected(binding)!!
        val second = state.connected(binding)!!
        assertFalse(state.acceptsSnapshot(binding, first))
        assertTrue(state.acceptsSnapshot(binding, second))
    }

    @Test fun detachedAndForeignScreenCannotPublish() {
        val state = ServiceControlPublication()
        val binding = state.attach()!!
        val request = state.connected(binding)!!
        val other = ServiceControlPublication()
        val foreign = other.attach()!!
        val foreignRequest = other.connected(foreign)!!
        assertFalse(state.acceptsSnapshot(binding, foreignRequest))
        assertNull(state.connected(foreign))
        state.detach()
        assertFalse(state.acceptsSnapshot(binding, request))
        assertFalse(state.acceptsLive(binding))
        assertFalse(state.disconnected(binding))
    }
}
