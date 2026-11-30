package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootLogWakeupPolicyTest {
    private val names = setOf("sing-box.log", "asteriskd.log", "error.log")

    @Test fun acceptsOnlyRelevantDirectoryEvents() {
        // Linux inotify masks, identical to Android FileObserver constants.
        assertTrue(RootLogWakeupPolicy.matches(0x02, "sing-box.log", names))
        assertTrue(RootLogWakeupPolicy.matches(0x80, "error.log", names))
        assertTrue(RootLogWakeupPolicy.matches(0x400, null, names))
        assertFalse(RootLogWakeupPolicy.matches(0x01, "sing-box.log", names))
        assertFalse(RootLogWakeupPolicy.matches(0x02, "other.log", names))
        assertFalse(RootLogWakeupPolicy.matches(0x02, null, names))
    }

    @Test fun eventsNeverBypassBackoffOrBacklogDraining() {
        assertEquals(1500L, RootLogWakeupPolicy.delayMs(0, true, 0, true))
        assertEquals(3000L, RootLogWakeupPolicy.delayMs(1, true, 0, true))
        assertEquals(30000L, RootLogWakeupPolicy.delayMs(5, false, 0, true))
        assertEquals(30000L, RootLogWakeupPolicy.delayMs(0, false, 1, true))
        assertEquals(3000L, RootLogWakeupPolicy.delayMs(0, false, 1, false))
        assertEquals(12000L, RootLogWakeupPolicy.delayMs(0, false, 3, false))
    }
}
