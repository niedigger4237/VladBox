package com.niefigger.hub.ui.navigation

import org.junit.Assert.*
import org.junit.Test

class MainNavigationPublicationTest {
    @Test fun unsafeRequestDoesNotReplacePending() {
        val state = MainNavigationPublication()
        val ticket = state.begin(true)!!
        assertNull(state.begin(false))
        assertTrue(state.hasPending)
        assertTrue(state.complete(ticket, true))
        assertFalse(state.hasPending)
    }

    @Test fun latestRequestOwnsPublication() {
        val state = MainNavigationPublication()
        val first = state.begin(true)!!
        val second = state.begin(true)!!
        assertFalse(state.complete(first, true))
        assertTrue(state.hasPending)
        assertTrue(state.complete(second, true))
        assertFalse(state.hasPending)
    }

    @Test fun replacedOrMissingFragmentCannotPublish() {
        val state = MainNavigationPublication()
        val ticket = state.begin(true)!!
        assertFalse(state.complete(ticket, false))
        assertFalse(state.hasPending)
        assertFalse(state.complete(ticket, true))
    }

    @Test fun closeRejectsPendingAndFutureRequests() {
        val state = MainNavigationPublication()
        val ticket = state.begin(true)!!
        state.close()
        assertFalse(state.hasPending)
        assertFalse(state.complete(ticket, true))
        assertNull(state.begin(true))
    }

    @Test fun anotherActivityCannotCompleteTicket() {
        val state = MainNavigationPublication()
        val own = state.begin(true)!!
        val foreign = MainNavigationPublication().begin(true)!!
        assertFalse(state.complete(foreign, true))
        assertTrue(state.complete(own, true))
    }
}
