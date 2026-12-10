package com.niefigger.hub.bg.root

import org.junit.Assert.assertEquals
import org.junit.Test

class RootTetherSelectorPolicyTest {
    @Test fun disabledTypesProduceNoDefaults() {
        assertEquals(emptyList<String>(), rootTetherSelectors(false, false, false, false, ""))
    }

    @Test fun defaultSelectorsKeepTheirOriginalOrder() {
        assertEquals(listOf("wlan+", "ap+", "softap+", "rndis+", "usb+", "ncm+", "bnep+", "bt-pan+", "eth+"),
            rootTetherSelectors(true, true, true, true, ""))
        assertEquals(listOf("bnep+", "bt-pan+"), rootTetherSelectors(false, false, true, false, ""))
    }

    @Test fun customSelectorsRetainOrderAndDeduplicateDefaults() {
        assertEquals(listOf("wlan+", "ap+", "softap+", "eth0", "usb0", "ap1", "usb+"),
            rootTetherSelectors(true, false, false, false, "eth0,ap+\nusb0 ap1,eth0,usb+"))
    }

    @Test fun historicalFilterIsNotTheStrictIgnoredInterfaceValidator() {
        val longName = "a".repeat(16)
        assertEquals(listOf("lo+", "asterisk0", "hevtun0", longName, "ap0"),
            rootTetherSelectors(false, false, false, false,
                "lo lo+ asterisk0 hevtun0 $longName ap0 ap* ap++ ap:0 ap0;usb0 ap0\tusb0"))
    }

    @Test fun limitAppliesAfterFilteringAndDeduplication() {
        val custom = (0 until 50).joinToString(",") { "custom$it" }
        val expected = listOf("eth+") + (0 until 31).map { "custom$it" }
        assertEquals(expected, rootTetherSelectors(false, false, false, true, "lo,eth+,bad*,$custom,custom0"))
    }
}
