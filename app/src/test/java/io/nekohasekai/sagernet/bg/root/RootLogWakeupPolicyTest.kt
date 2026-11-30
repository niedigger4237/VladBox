package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootLogWakeupPolicyTest {
    private val dir = "/data/adb/nekobox/run/logs"
    private val names = setOf("sing-box.log", "asteriskd.log", "error.log")

    @Test fun acceptsOnlyRelevantDirectoryEvents() {
        assertTrue(RootLogWakeupPolicy.matches("c\t$dir\tsing-box.log", dir, names))
        assertTrue(RootLogWakeupPolicy.matches("m\t$dir\terror.log", dir, names))
        assertTrue(RootLogWakeupPolicy.matches("D\t$dir", dir, names))
        assertFalse(RootLogWakeupPolicy.matches("a\t$dir\tsing-box.log", dir, names))
        assertFalse(RootLogWakeupPolicy.matches("c\t$dir\tother.log", dir, names))
        assertFalse(RootLogWakeupPolicy.matches("c\t/other\tsing-box.log", dir, names))
        assertFalse(RootLogWakeupPolicy.matches("inotifyd: permission denied", dir, names))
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
