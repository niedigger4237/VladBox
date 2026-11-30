package io.nekohasekai.sagernet.bg.proto

import org.junit.Assert.*
import org.junit.Test

class SessionTrafficBufferTest {
    @Test fun preservesOnlyCurrentSession() {
        val buffer = SessionTrafficBuffer()
        buffer.record(1, 1000, 2, 3)
        assertEquals(0, buffer.snapshot(1, 1000).size)
        buffer.setSession(1)
        buffer.record(1, 1000, 2, 3)
        buffer.setSession(1)
        assertArrayEquals(longArrayOf(1000, 2, 3), buffer.snapshot(1, 1000))
        buffer.setSession(2)
        buffer.record(1, 2000, 8, 9)
        buffer.record(2, 2000, 4, 5)
        assertEquals(0, buffer.snapshot(1, 2000).size)
        assertArrayEquals(longArrayOf(2000, 4, 5), buffer.snapshot(2, 2000))
        buffer.setSession(0)
        assertEquals(0, buffer.snapshot(2, 2000).size)
    }

    @Test fun boundsHistoryAndRejectsOutOfOrderMeasurements() {
        val buffer = SessionTrafficBuffer()
        buffer.setSession(1)
        for (i in 1..1000) buffer.record(1, i * 250L, i.toLong(), 0)
        buffer.record(1, 249999, 99999, 99999)
        val packed = buffer.snapshot(1, 250000)
        assertTrue(packed.size <= 120 * 3)
        assertTrue(packed.first() >= 190000)
        assertEquals(250000L, packed[packed.size - 3])
        assertEquals(1000L, packed[packed.size - 2])
        assertEquals(0, buffer.snapshot(1, 311000).size)
    }
}
