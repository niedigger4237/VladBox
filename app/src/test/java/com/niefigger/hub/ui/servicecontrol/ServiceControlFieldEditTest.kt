package com.niefigger.hub.ui.servicecontrol

import org.junit.Assert.*
import org.junit.Test

class ServiceControlFieldEditTest {
    @Test fun currentDraftCommitsTrimmedText() {
        var value = "old"
        assertTrue(ServiceControlFieldEdit.commit("old", " new ", { true }, { value }, { value = it }))
        assertEquals("new", value)
    }

    @Test fun externalChangeRejectsStaleDraft() {
        var value = "external"
        assertFalse(ServiceControlFieldEdit.commit("old", "new", { true }, { value }, { value = it }))
        assertEquals("external", value)
    }

    @Test fun inactiveEditorDoesNotReadOrWrite() {
        assertFalse(ServiceControlFieldEdit.commit("old", "new", { false },
            { error("unexpected read") }, { error("unexpected write") }))
    }

    @Test fun blankDraftClearsField() {
        var value = "old"
        assertTrue(ServiceControlFieldEdit.commit("old", "   ", { true }, { value }, { value = it }))
        assertEquals("", value)
    }

    @Test fun confirmedDailyScheduleUsesSameComparison() {
        var value = "0 8 * * *"
        assertTrue(ServiceControlFieldEdit.commit(value, "30 9 * * *", { true }, { value }, { value = it }))
        assertFalse(ServiceControlFieldEdit.commit("0 8 * * *", "0 10 * * *", { true }, { value }, { value = it }))
        assertEquals("30 9 * * *", value)
    }
}
