package com.niefigger.hub.util.diagnostics

import org.junit.Assert.*
import org.junit.Test

class CrashRebirthPolicyTest {
    @Test fun onlyOneAutomaticRestartPerWindow() {
        assertTrue(CrashRebirthPolicy.allow(1000L, null))
        assertFalse(CrashRebirthPolicy.allow(1000L, 1000L))
        assertFalse(CrashRebirthPolicy.allow(60999L, 1000L))
        assertTrue(CrashRebirthPolicy.allow(61000L, 1000L))
        assertTrue(CrashRebirthPolicy.allow(500L, 1000L))
    }
}
