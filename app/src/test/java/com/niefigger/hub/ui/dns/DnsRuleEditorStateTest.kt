package com.niefigger.hub.ui.dns

import com.niefigger.hub.fmt.ManagedDnsRules.Rule
import org.junit.Assert.*
import org.junit.Test

class DnsRuleEditorStateTest {
    private fun loaded() = DnsRuleEditorState().apply {
        assertTrue(load("profile", "original-json", listOf(Rule(id = "one"))))
    }

    @Test fun saveCapturesExactProfileSourceAndIndependentList() {
        val state = loaded()
        val baseline = state.loaded!!
        val next = mutableListOf(Rule(id = "two"))
        val request = state.begin(baseline, next)!!
        next.clear()
        assertEquals("profile", request.baseline.profileId)
        assertEquals("original-json", request.baseline.source)
        assertEquals(listOf("two"), request.rules.map { it.id })
        assertEquals(listOf("one"), state.loaded!!.rules.map { it.id })
    }

    @Test fun busyRejectsDuplicateAndSuccessRejectsOldCompositionBaseline() {
        val state = loaded()
        val baseline = state.loaded!!
        val request = state.begin(baseline, emptyList())!!
        assertTrue(state.busy)
        assertNull(state.begin(baseline, emptyList()))
        assertTrue(state.commit(request, "new-json"))
        assertTrue(state.finish(request))
        assertFalse(state.busy)
        assertEquals("new-json", state.loaded!!.source)
        assertTrue(state.loaded!!.rules.isEmpty())
        assertNull(state.begin(baseline, listOf(Rule())))
        assertNotNull(state.begin(state.loaded, listOf(Rule())))
    }

    @Test fun failedRequestPreservesBaselineAndAllowsRetry() {
        val state = loaded()
        val baseline = state.loaded!!
        val request = state.begin(baseline, emptyList())!!
        assertTrue(state.finish(request))
        assertSame(baseline, state.loaded)
        val retry = state.begin(baseline, emptyList())!!
        assertFalse(state.commit(request, "stale"))
        assertFalse(state.finish(request))
        assertTrue(state.busy)
        assertTrue(state.commit(retry, "retry"))
        assertTrue(state.finish(retry))
    }

    @Test fun closingInvalidatesOutstandingSaveAndPreventsNewLoad() {
        val state = loaded()
        val request = state.begin(state.loaded, emptyList())!!
        state.close()
        assertFalse(state.busy)
        assertFalse(state.commit(request, "late"))
        assertFalse(state.finish(request))
        assertNull(state.begin(state.loaded, emptyList()))
        assertFalse(state.load("other", "[]", emptyList()))
    }

    @Test fun loadIsOneTimeAndUnloadedOrForeignBaselinesCannotSave() {
        val state = DnsRuleEditorState()
        assertNull(state.begin(null, emptyList()))
        assertTrue(state.load("profile", "[]", emptyList()))
        assertFalse(state.load("different", "[]", emptyList()))
        assertNull(state.begin(loaded().loaded, emptyList()))
    }
}
