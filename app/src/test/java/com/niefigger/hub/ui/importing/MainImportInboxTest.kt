package com.niefigger.hub.ui.importing

import org.junit.Assert.*
import org.junit.Test

class MainImportInboxTest {
    @Test fun initialDeliveryIsAdmittedOnce() {
        val inbox = MainImportInbox()
        assertTrue(inbox.admitInitial(false))
        assertTrue(inbox.initialHandled)
        assertFalse(inbox.admitInitial(false))
    }

    @Test fun restoredDeliveryDoesNotReplay() {
        val inbox = MainImportInbox()
        assertFalse(inbox.admitInitial(true))
        assertFalse(inbox.admitInitial(false))
    }

    @Test fun recreationReleasesUnconfirmedRequest() {
        val inbox = MainImportInbox()
        val old = Any()
        val current = Any()
        inbox.offer("first", MainImportInbox.Kind.PROFILE)
        val request = inbox.claim(old)!!
        assertNull(inbox.claim(current))
        inbox.release(old)
        assertSame(request, inbox.claim(current))
        assertFalse(inbox.complete(old, request))
        assertTrue(inbox.complete(current, request))
        assertNull(inbox.claim(current))
    }

    @Test fun confirmedRequestCannotBeReplayedOrCompletedTwice() {
        val inbox = MainImportInbox()
        val owner = Any()
        inbox.offer("first", MainImportInbox.Kind.SUBSCRIPTION)
        val request = inbox.claim(owner)!!
        assertTrue(inbox.complete(owner, request))
        assertFalse(inbox.complete(owner, request))
        inbox.release(owner)
        assertNull(inbox.claim(Any()))
    }

    @Test fun distinctDeliveriesOfIdenticalLinkStayInOrder() {
        val inbox = MainImportInbox()
        val owner = Any()
        inbox.offer("same", MainImportInbox.Kind.PROFILE)
        inbox.offer("same", MainImportInbox.Kind.PROFILE)
        val first = inbox.claim(owner)!!
        assertTrue(inbox.complete(owner, first))
        val second = inbox.claim(owner)!!
        assertNotSame(first, second)
        assertFalse(inbox.complete(owner, first))
        assertTrue(inbox.complete(owner, second))
    }

    @Test fun previousScreenCannotReleaseNewOwner() {
        val inbox = MainImportInbox()
        val first = Any()
        val second = Any()
        inbox.offer("link", MainImportInbox.Kind.SUBSCRIPTION)
        val request = inbox.claim(first)!!
        inbox.release(first)
        assertSame(request, inbox.claim(second))
        inbox.release(first)
        assertTrue(inbox.owns(second, request))
        assertTrue(inbox.complete(second, request))
    }
}
