package com.niefigger.hub.ui.profile

import org.junit.Assert.*
import org.junit.Test

class ProfileEditorActionPolicyTest {
    @Test fun cacheMustMatchBoundEditorIdentity() {
        assertTrue(ProfileEditorActionPolicy.ownsCache(7L, 7L))
        assertFalse(ProfileEditorActionPolicy.ownsCache(7L, 8L))
        assertFalse(ProfileEditorActionPolicy.ownsCache(0L, 7L))
        assertTrue(ProfileEditorActionPolicy.ownsCache(0L, 0L))
    }

    @Test fun confirmedCurrentProfileAndGroupMustMatch() {
        assertTrue(ProfileEditorActionPolicy.matchesDeleteTarget(7L, 7L, 7L, 2L, 7L, 2L))
        assertFalse(ProfileEditorActionPolicy.matchesDeleteTarget(7L, 8L, 7L, 2L, 7L, 2L))
        assertFalse(ProfileEditorActionPolicy.matchesDeleteTarget(7L, 7L, 8L, 2L, 8L, 2L))
        assertFalse(ProfileEditorActionPolicy.matchesDeleteTarget(7L, 7L, 7L, 2L, 8L, 2L))
    }

    @Test fun missingMovedAndNewProfileCannotPassDeletePreflight() {
        assertFalse(ProfileEditorActionPolicy.matchesDeleteTarget(7L, 7L, 7L, 2L, null, null))
        assertFalse(ProfileEditorActionPolicy.matchesDeleteTarget(7L, 7L, 7L, 2L, 7L, 3L))
        assertFalse(ProfileEditorActionPolicy.matchesDeleteTarget(0L, 0L, 0L, 2L, 0L, 2L))
    }
}
