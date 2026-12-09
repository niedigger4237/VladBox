package com.niefigger.hub.ui.dns

import com.niefigger.hub.fmt.ManagedDnsRules.Rule
import org.junit.Assert.*
import org.junit.Test

class DnsRuleEditorSessionTest {
    private fun session() = DnsRuleEditorSession().apply {
        editorState.load("profile", "[]", emptyList())
    }

    @Test fun ruleDraftRetainsInvalidRawTtlAndSelectedSetsWithoutMutatingOriginal() {
        val session = session()
        val rule = Rule(id = "one", name = "original", domains = "example.org")
        session.openRule(session.editorState.loaded, rule)
        val draft = session.editor.value!!
        draft.name.value = "edited"
        draft.rewriteTtl.value = "invalid"
        draft.selectedSrs.value = setOf("geosite:private")
        draft.responseSrs.value = setOf("geoip:private")
        assertTrue(session.canRetain())
        assertSame(draft, session.editor.value)
        assertEquals("invalid", draft.rewriteTtl.value)
        assertEquals("original", rule.name)
        assertNull(rule.rewriteTtl)
        assertEquals(setOf("geosite:private"), draft.selectedSrs.value)
        assertEquals(setOf("geoip:private"), draft.responseSrs.value)
    }

    @Test fun staleBaselineAndPendingSaveCannotOpenRule() {
        val session = session()
        val baseline = session.editorState.loaded!!
        val save = session.editorState.begin(baseline, emptyList())!!
        session.openRule(baseline, Rule())
        assertNull(session.editor.value)
        assertFalse(session.canRetain())
        session.editorState.commit(save, "[ ]")
        session.editorState.finish(save)
        session.openRule(baseline, Rule())
        assertNull(session.editor.value)
        session.openRule(session.editorState.loaded, Rule(id = "new"))
        assertEquals("new", session.editor.value!!.rule.id)
    }

    @Test fun ipWizardRetainsTargetsAndClearingDialogsDoesNotChangeRules() {
        val session = session()
        val baseline = session.editorState.loaded!!
        val draft = DnsIpWizardDraft(baseline, "dns-direct", "dns-local")
        session.ipWizard.value = draft
        draft.initialTarget.value = "dns-remote"
        session.openRule(baseline, Rule())
        session.copyPicker.value = true
        session.deleting.value = Rule()
        assertEquals("dns-remote", session.ipWizard.value!!.initialTarget.value)
        session.clearDialogs()
        assertNull(session.ipWizard.value)
        assertNull(session.editor.value)
        assertNull(session.deleting.value)
        assertFalse(session.copyPicker.value)
        assertSame(baseline, session.editorState.loaded)
    }

    @Test fun unloadedSessionCannotBeRetainedAndNewSessionHasNoDraft() {
        val first = session()
        first.openRule(first.editorState.loaded, Rule())
        val second = DnsRuleEditorSession()
        assertFalse(second.canRetain())
        assertNull(second.editor.value)
        assertNull(second.ipWizard.value)
    }
}
