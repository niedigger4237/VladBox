package com.niefigger.hub.bg.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Characterize the current RootDaemon validation before extracting Interface Policy. */
class RootInterfaceValidationTest {
    @Test fun acceptsEmptyListsAndSupportedSeparators() {
        for (input in listOf("", "   ", ",;\n\t", "ap0,usb0;eth0\n\trndis0")) {
            assertTrue("TUN: $input", RootDaemon.validTunInterfaces(input))
            assertTrue("Ignored: $input", RootDaemon.validIgnoredInterfaces(input))
        }
    }

    @Test fun acceptsLiteralNamesAndEnforcesBaseNameLength() {
        for (name in listOf("ap0", "eth0.123", "usb_0", "bt-pan0", "a".repeat(15))) {
            assertTrue(name, RootDaemon.validTunInterfaces(name))
            assertTrue(name, RootDaemon.validIgnoredInterfaces(name))
        }
        val tooLong = "a".repeat(16)
        assertFalse(RootDaemon.validTunInterfaces(tooLong))
        assertFalse(RootDaemon.validIgnoredInterfaces(tooLong))
        assertFalse(RootDaemon.validIgnoredInterfaces(tooLong + "+"))
    }

    @Test fun wildcardIsAllowedOnlyForIgnoredSelectors() {
        for (selector in listOf("wlan+", "rndis+", "a".repeat(15) + "+")) {
            assertFalse(selector, RootDaemon.validTunInterfaces(selector))
            assertTrue(selector, RootDaemon.validIgnoredInterfaces(selector))
        }
        for (selector in listOf("+", "ap++", "ap+0", "*", "ap*")) {
            assertFalse(selector, RootDaemon.validIgnoredInterfaces(selector))
        }
    }

    @Test fun rejectsReservedInterfacesAndUnsafeNameCharacters() {
        for (name in listOf("lo", RootDaemon.TUN_DEVICE, RootDaemon.HEV_TUN_DEVICE)) {
            assertFalse(name, RootDaemon.validTunInterfaces(name))
            assertFalse(name, RootDaemon.validIgnoredInterfaces(name))
            assertFalse(name, RootDaemon.validIgnoredInterfaces(name + "+"))
        }
        for (name in listOf("ap/0", "ap:0", "ap@0", "ap\$0", "ap|0", "ap(0)", "ap=0")) {
            assertFalse(name, RootDaemon.validTunInterfaces(name))
            assertFalse(name, RootDaemon.validIgnoredInterfaces(name))
        }
    }

    @Test fun limitsDistinctEntriesRatherThanRawTokenCount() {
        val sixteen = (0 until 16).joinToString(",") { "ap$it" }
        val seventeen = sixteen + ",ap16"
        val repeated = List(40) { "ap0" }.joinToString(" ")
        for (input in listOf(sixteen, repeated, sixteen + ";ap0")) {
            assertTrue(RootDaemon.validTunInterfaces(input))
            assertTrue(RootDaemon.validIgnoredInterfaces(input))
        }
        assertFalse(RootDaemon.validTunInterfaces(seventeen))
        assertFalse(RootDaemon.validIgnoredInterfaces(seventeen))
        assertFalse(RootDaemon.validIgnoredInterfaces("ap0," + RootDaemon.TUN_DEVICE))
    }
}
