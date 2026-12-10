package com.niefigger.hub.bg.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the same interface rules without Android or RootDaemon initialization. */
class RootInterfacePolicyTest {
    private val reserved = setOf("lo", "asterisk0", "hevtun0")
    private fun validTunInterfaces(value: String) = RootInterfacePolicy.validTunInterfaces(value, reserved)
    private fun validIgnoredInterfaces(value: String) = RootInterfacePolicy.validIgnoredInterfaces(value, reserved)

    @Test fun acceptsEmptyListsAndSupportedSeparators() {
        for (input in listOf("", "   ", ",;\n\t", "ap0,usb0;eth0\n\trndis0")) {
            assertTrue("TUN: $input", validTunInterfaces(input))
            assertTrue("Ignored: $input", validIgnoredInterfaces(input))
        }
    }

    @Test fun acceptsLiteralNamesAndEnforcesBaseNameLength() {
        for (name in listOf("ap0", "eth0.123", "usb_0", "bt-pan0", "a".repeat(15))) {
            assertTrue(name, validTunInterfaces(name))
            assertTrue(name, validIgnoredInterfaces(name))
        }
        val tooLong = "a".repeat(16)
        assertFalse(validTunInterfaces(tooLong))
        assertFalse(validIgnoredInterfaces(tooLong))
        assertFalse(validIgnoredInterfaces(tooLong + "+"))
    }

    @Test fun wildcardIsAllowedOnlyForIgnoredSelectors() {
        for (selector in listOf("wlan+", "rndis+", "a".repeat(15) + "+")) {
            assertFalse(selector, validTunInterfaces(selector))
            assertTrue(selector, validIgnoredInterfaces(selector))
        }
        for (selector in listOf("+", "ap++", "ap+0", "*", "ap*")) {
            assertFalse(selector, validIgnoredInterfaces(selector))
        }
    }

    @Test fun rejectsReservedInterfacesAndUnsafeNameCharacters() {
        for (name in listOf("lo", "asterisk0", "hevtun0")) {
            assertFalse(name, validTunInterfaces(name))
            assertFalse(name, validIgnoredInterfaces(name))
            assertFalse(name, validIgnoredInterfaces(name + "+"))
        }
        for (name in listOf("ap/0", "ap:0", "ap@0", "ap\$0", "ap|0", "ap(0)", "ap=0")) {
            assertFalse(name, validTunInterfaces(name))
            assertFalse(name, validIgnoredInterfaces(name))
        }
    }

    @Test fun limitsDistinctEntriesRatherThanRawTokenCount() {
        val sixteen = (0 until 16).joinToString(",") { "ap$it" }
        val seventeen = sixteen + ",ap16"
        val repeated = List(40) { "ap0" }.joinToString(" ")
        for (input in listOf(sixteen, repeated, sixteen + ";ap0")) {
            assertTrue(validTunInterfaces(input))
            assertTrue(validIgnoredInterfaces(input))
        }
        assertFalse(validTunInterfaces(seventeen))
        assertFalse(validIgnoredInterfaces(seventeen))
        assertFalse(validIgnoredInterfaces("ap0,asterisk0"))
    }
}
