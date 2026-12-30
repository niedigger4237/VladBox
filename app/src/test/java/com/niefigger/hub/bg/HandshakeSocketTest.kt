package com.niefigger.hub.bg

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HandshakeSocketTest {
    private class Fixture(val fault: String = "") : HandshakeSocket.Operations {
        val calls = arrayListOf<String>()
        val events = arrayListOf<String>()
        var generation = 42L
        fun control(fd: Int = 7, expected: Long = 0): Long =
            HandshakeSocket.control(fd, expected, this) { events.add(it) }
        private fun visit(name: String) {
            calls.add(name)
            if (fault == name) throw IOException("private failure including peer and descriptor")
        }
        override fun network(): Long {
            visit("network")
            return generation
        }
        override fun duplicate() = visit("duplicate")
        override fun isSocket(): Boolean {
            visit("type")
            return fault != "notSocket"
        }
        override fun bind() = visit("bind")
        override fun protect(): Boolean {
            visit("protect")
            if (fault == "switch") generation++
            if (fault == "security") throw SecurityException("private")
            return fault != "false"
        }
        override fun close() = visit("close")
    }

    @Test fun copyBindProtectCloseRecheckBeforeGoConnects() {
        val f = Fixture()
        assertEquals(42L, f.control(expected = 42))
        assertEquals(listOf("network", "duplicate", "type", "bind", "protect", "close", "network"), f.calls)
        assertEquals("HD3 socket=READY result=OK errno=0", f.events.single())
    }

    @Test fun rejectMissingUnderlayStaleGenerationAndInvalidFdBeforeDup() {
        for ((generation, fd, expected) in listOf(Triple(0L, 3, 0L), Triple(17L, 3, 42L), Triple(42L, -1, 0L))) {
            val f = Fixture().also { it.generation = generation }
            assertThrows(IOException::class.java) { f.control(fd, expected) }
            assertEquals(listOf("network"), f.calls)
        }
    }

    @Test fun failClosedAndReleaseDuplicateExactlyOnce() {
        for ((fault, code) in mapOf(
            "duplicate" to "DUP result=IO", "notSocket" to "TYPE result=INVALID",
            "bind" to "BIND result=IO", "false" to "PROTECT result=REJECTED",
            "security" to "PROTECT result=DENIED", "switch" to "RECHECK result=CHANGED",
            "close" to "CLOSE result=IO"
        )) {
            val f = Fixture(fault)
            val error = assertThrows(IOException::class.java) { f.control() }
            assertEquals("HD3 socket=$code errno=0", f.events.single())
            assertEquals(f.events.single(), error.message)
            assertNull(error.cause)
            assertEquals(if (fault == "duplicate") 0 else 1, f.calls.count { it == "close" })
            if (fault in setOf("duplicate", "notSocket", "bind")) assertFalse("protect" in f.calls)
        }
    }
}
