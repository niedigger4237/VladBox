package com.niefigger.hub.ui.profile

import com.niefigger.hub.fmt.socks.SOCKSBean
import org.junit.Assert.*
import org.junit.Test

class ProfileJsonEditRequestTest {
    @Test fun requestRetainsDraftAndDirtyAcrossChildRecreation() {
        val request = ProfileJsonEditRequest.open(ProfileJsonEditRequest.Kind.CONFIG, "{}")
        try {
            assertFalse(request.dirty)
            request.update("{")
            val restored = ProfileJsonEditRequest.find(request.token)!!
            assertSame(request, restored)
            assertEquals("{", restored.draft)
            assertTrue(restored.dirty)
        } finally { ProfileJsonEditRequest.release(request) }
        assertNull(ProfileJsonEditRequest.find(request.token))
    }

    @Test fun acceptedConfigChangesOnlyConfigAndIsConsumedOnce() {
        val request = ProfileJsonEditRequest.open(ProfileJsonEditRequest.Kind.CONFIG, "{}")
        val bean = SOCKSBean().apply { customConfigJson = "{}"; customOutboundJson = "outbound" }
        try {
            request.accept("new config")
            assertTrue(request.applyResult(request.token, true, bean))
            assertEquals("new config", bean.customConfigJson)
            assertEquals("outbound", bean.customOutboundJson)
            assertFalse(request.applyResult(request.token, true, bean))
        } finally { ProfileJsonEditRequest.release(request) }
    }

    @Test fun outboundAcceptsBlankWithoutChangingConfig() {
        val request = ProfileJsonEditRequest.open(ProfileJsonEditRequest.Kind.OUTBOUND, "{}")
        val bean = SOCKSBean().apply { customConfigJson = "config"; customOutboundJson = "{}" }
        try {
            request.accept("")
            assertTrue(request.applyResult(request.token, true, bean))
            assertEquals("", bean.customOutboundJson)
            assertEquals("config", bean.customConfigJson)
        } finally { ProfileJsonEditRequest.release(request) }
    }

    @Test fun cancellationOrWrongTokenDoesNotMutateBean() {
        val request = ProfileJsonEditRequest.open(ProfileJsonEditRequest.Kind.CONFIG, "{}")
        val bean = SOCKSBean().apply { customConfigJson = "{}" }
        try {
            request.update("draft")
            assertFalse(request.applyResult(request.token, true, bean))
            request.accept("formatted")
            assertFalse(request.applyResult(request.token, false, bean))
            assertFalse(request.applyResult("unrelated", true, bean))
            assertEquals("{}", bean.customConfigJson)
        } finally { ProfileJsonEditRequest.release(request) }
    }

    @Test fun simultaneousRequestsHaveIndependentTokensAndDrafts() {
        val first = ProfileJsonEditRequest.open(ProfileJsonEditRequest.Kind.CONFIG, "one")
        val second = ProfileJsonEditRequest.open(ProfileJsonEditRequest.Kind.CONFIG, "two")
        try {
            assertNotEquals(first.token, second.token)
            first.update("changed")
            assertEquals("two", ProfileJsonEditRequest.find(second.token)!!.draft)
            assertEquals("changed", ProfileJsonEditRequest.find(first.token)!!.draft)
        } finally {
            ProfileJsonEditRequest.release(first)
            ProfileJsonEditRequest.release(second)
        }
    }
}
