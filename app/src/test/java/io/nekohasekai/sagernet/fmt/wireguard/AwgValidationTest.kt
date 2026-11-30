package io.nekohasekai.sagernet.fmt.wireguard

import org.junit.Assert.*
import org.junit.Test

class AwgValidationTest {
    private fun check(headers: List<String> = List(4) { "" },
                      padding: List<Int> = List(4) { 12 },
                      key: String = "",
                      ranges: Map<String, String> = emptyMap(),
                      signatures: List<String> = emptyList()): String? =
        AwgValidation.error(listOf(4, 40, 70), padding, headers, ranges, key, signatures)

    @Test fun unsignedRangesAndDefaultHeaders() {
        assertNull(check(headers = listOf("100-110", "200", "300", "4294967295")))
        assertNotNull(check(headers = listOf("100-110", "110", "", "")))
        assertNotNull(check(headers = listOf("2", "", "", "")))
        assertNotNull(check(headers = listOf("4294967296", "", "", "")))
        assertNotNull(check(ranges = mapOf("Rekey timeout" to "8-2")))
    }

    @Test fun cpsAcceptsPinnedCoreTags() {
        assertNull(check(signatures = listOf("", "<b 0x0102><r 4>", "<rc 2> <rd 3><t><c>", "<d><ds><dz 2>", "<r 0><r +1>")))
        assertNull(check(signatures = listOf("<b ABcd>")))
        assertNull(check(signatures = listOf("<r 65503><t>")))
    }

    @Test fun cpsRejectsInvalidSyntaxAndLengths() {
        for (signature in listOf(
            "plain text", "<>", "<r 5", "<r -1>", "<r>", "<rc abc>", "<rd 999999999999999999999>",
            "<dz -1>", "<b 0x>", "<b 123>", "<b xx>", "<b 0XAB>", "<t extra>", "<c 4>",
            "<unknown 1>", "<r 4 extra>", "<r <t>>", "<r 1>junk", "<r 1>\n<t>",
            "<r 65508>", "<r 65504><t>", "<r 40000><r 40000>"
        )) {
            assertTrue("Invalid signature: $signature", check(signatures = listOf("", "", signature))?.startsWith("I3:") == true)
        }
    }

    @Test fun cpsLimitsArePerPacket() {
        assertNull(check(signatures = listOf("<r 65507>", "<r 65507>")))
    }

    @Test fun headerProtectionAndPadding() {
        val key = "B" + "A".repeat(42) + "="
        assertNull(check(key = key))
        assertNotNull(check(key = key, padding = listOf(11, 12, 12, 12)))
        assertNotNull(check(key = "bad"))
        assertNotNull(check(padding = listOf(65536, 12, 12, 12)))
    }
}
