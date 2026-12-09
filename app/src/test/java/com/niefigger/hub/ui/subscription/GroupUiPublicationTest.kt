package com.niefigger.hub.ui.subscription

import org.junit.Assert.*
import org.junit.Test

class GroupUiPublicationTest {
    @Test fun onlyResumedOwnerCanPublish() {
        val state = GroupUiPublication()
        assertNull(state.capture())
        state.resume()
        val epoch = state.capture()!!
        assertTrue(state.accepts(epoch))
        state.pause()
        assertFalse(state.accepts(epoch))
    }

    @Test fun delayedDiffCannotPublishAfterResume() {
        val state = GroupUiPublication()
        state.resume()
        val old = state.capture()!!
        state.pause()
        state.resume()
        assertFalse(state.accepts(old))
        assertTrue(state.accepts(state.capture()!!))
    }

    @Test fun anotherAdapterCannotAcceptOldEpoch() {
        val old = GroupUiPublication()
        val current = GroupUiPublication()
        old.resume()
        current.resume()
        assertFalse(current.accepts(old.capture()!!))
    }
}
