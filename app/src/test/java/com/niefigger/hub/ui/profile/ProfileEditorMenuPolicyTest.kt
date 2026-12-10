package com.niefigger.hub.ui.profile

import org.junit.Assert.*
import org.junit.Test

class ProfileEditorMenuPolicyTest {
    @Test fun newProfileDoesNotQueryGroups() {
        assertFalse(ProfileEditorMenuPolicy.canMove(
            { 0L }, { error("unexpected group lookup") }, { error("unexpected group count") },
        ))
    }

    @Test fun missingOrNonBasicGroupDoesNotCountOtherGroups() {
        val calls = mutableListOf<String>()
        assertFalse(ProfileEditorMenuPolicy.canMove(
            { calls.add("id"); 7L },
            { calls.add("group"); false },
            { error("unexpected group count") },
        ))
        assertEquals(listOf("id", "group"), calls)
    }

    @Test fun existingBasicProfileRequiresMoreThanOneBasicGroup() {
        for (count in listOf(0, 1, 2, 3)) {
            val calls = mutableListOf<String>()
            assertEquals(count > 1, ProfileEditorMenuPolicy.canMove(
                { calls.add("id"); 7L },
                { calls.add("group"); true },
                { calls.add("count"); count },
            ))
            assertEquals(listOf("id", "group", "count"), calls)
        }
    }

    @Test fun shortcutReadsIdentityOnlyAtSupportedSdk() {
        assertFalse(ProfileEditorMenuPolicy.canCreateShortcut(25) { error("unexpected id read") })
        assertFalse(ProfileEditorMenuPolicy.canCreateShortcut(26) { 0L })
        assertTrue(ProfileEditorMenuPolicy.canCreateShortcut(26) { 7L })
        assertTrue(ProfileEditorMenuPolicy.canCreateShortcut(36) { 7L })
    }

    @Test fun storageFailurePropagatesWithoutAdditionalReads() {
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            ProfileEditorMenuPolicy.canMove({ 7L }, { throw failure }, { error("unexpected count") })
        }.exceptionOrNull())
    }
}
