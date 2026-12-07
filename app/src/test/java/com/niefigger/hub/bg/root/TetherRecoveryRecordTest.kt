package com.niefigger.hub.bg.root

import org.junit.Assert.assertEquals
import org.junit.Test

class TetherRecoveryRecordTest {
    private val boot = "01234567-89ab-cdef-0123-456789abcdef"
    private val suffix = "0123456789ab"
    private val tag = "NFV_G_$suffix"

    @Test fun ipv4EncodingIsCanonicalAndRetainsDistinctSubnets() {
        val down = listOf("rndis0" to "192.168.44.0/24", "ap0" to "192.168.45.0/24",
            "ap0" to "192.168.43.0/24", "ap0" to "192.168.43.0/24")
        val expected = "route 4 $boot $suffix 17901 17902 tun0\n" +
            "down ap0 192.168.43.0/24\ndown ap0 192.168.45.0/24\ndown rndis0 192.168.44.0/24\n"
        assertEquals(expected, TetherRecoveryRecord.route(4, boot, suffix, 17901, 17902, "tun0", down))
        assertEquals(expected, TetherRecoveryRecord.route(4, boot, suffix, 17901, 17902, "tun0", down.reversed()))
    }

    @Test fun ipv6EncodingPreservesOriginalPrefixTextAndLexicalOrder() {
        val down = listOf("ap0" to "2001:DB8:2::/64", "ap0" to "2001:db8:1::/64",
            "ap0" to "2001:DB8:2::/64")
        assertEquals("route 6 $boot $suffix 17903 17904 tun0\n" +
            "down ap0 2001:DB8:2::/64\ndown ap0 2001:db8:1::/64\n",
            TetherRecoveryRecord.route(6, boot, suffix, 17903, 17904, "tun0", down))
    }

    @Test fun guardEncodingSortsAndDeduplicatesNamesAndPreservesOffloadValue() {
        for (before in listOf("null", "0", "1")) {
            assertEquals("guard $tag $before\niface ap0\niface rndis0\n",
                TetherRecoveryRecord.guard(tag, before, listOf("rndis0", "ap0", "ap0")))
        }
    }

    @Test fun emptyRecordsRetainHeaderAndFinalNewlineWithoutInventingRows() {
        assertEquals("guard $tag null\n", TetherRecoveryRecord.guard(tag, "null", emptyList()))
        // Encoding does not replace validation: the executor rejects a route without downstreams.
        assertEquals("route 4 $boot $suffix 17901 17902 tun0\n",
            TetherRecoveryRecord.route(4, boot, suffix, 17901, 17902, "tun0", emptyList()))
    }
}
