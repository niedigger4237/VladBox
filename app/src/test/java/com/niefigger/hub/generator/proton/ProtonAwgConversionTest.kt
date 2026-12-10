package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.validation.ProtonAwgValidation
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.bouncycastle.util.encoders.Base64
import com.niefigger.hub.config.wireguard.ProtonConfExporter as Conf

class ProtonAwgConversionTest {
    private val key = Base64.toBase64String(ByteArray(32) { 7 })
    private fun source(extensions: String = "") = ProtonParser.parse(ProtonParser.Source("sample.conf", """
        [Interface]
        PrivateKey = $key
        Address = 10.2.0.2/32
        $extensions
        [Peer]
        PublicKey = $key
        AllowedIPs = 0.0.0.0/0
        Endpoint = 192.0.2.1:51820
    """.trimIndent()))
    private val options = Conf.Options(defaultI1 = "<b 0x01020304>")

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("Expected invalid or unsupported configuration")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun userJunkPresetWinsOverSource() {
        val p = source("Jc = 99\nJmin = 100\nJmax = 200")
        val heavy = Conf.awg(p, options.copy(junk = Conf.Junk.HEAVY))
        assertEquals("30", heavy["jc"])
        assertEquals("10", heavy["jmin"])
        assertEquals("30", heavy["jmax"])
        val custom = options.copy(junk = Conf.Junk.CUSTOM, jc = 4, jmin = 10, jmax = 20)
        assertEquals("4", Conf.awg(p, custom)["jc"])
        assertTrue(Conf.awg(p, custom.copy(noJunk = true)).keys.none { it in setOf("jc", "jmin", "jmax") })
        rejects { Conf.export(p, custom.copy(jmax = 9)) }
    }

    @Test fun preservesServerPaddingAndHeadersInAwgClashAndWireSock() {
        val p = source("S1 = 12\nS2 = 13\nS3 = 14\nS4 = 15\nH1 = 100-199\nH2 = 200\nH3 = 300\nH4 = 400")
        for (format in listOf(Conf.Format.AWG, Conf.Format.WIRESOCK)) {
            val text = Conf.export(p, options.copy(format = format)).text
            for (line in listOf("S1 = 12", "S2 = 13", "S3 = 14", "S4 = 15", "H1 = 100-199",
                "H2 = 200", "H3 = 300", "H4 = 400")) assertTrue(text.contains(line))
        }
        val yaml = ProtonStructuredExporter.clash(listOf(p), options.copy(format = Conf.Format.CLASH)).text
        assertTrue(yaml.contains("s3: 14"))
        assertTrue(yaml.contains("s4: 15"))
        assertTrue(yaml.contains("h1: \"100-199\""))
        rejects { ProtonStructuredExporter.xray(p, options.copy(format = Conf.Format.XRAY), 0) }
    }

    @Test fun rejectsMalformedOrOverlappingServerFields() {
        for (fields in listOf("S3 = -1", "S4 = 65536", "H1 = 0", "H1 = 4294967296",
            "H1 = 5-3", "H1 = 1-2", "H1 = 100-200\nH2 = 199-300",
            "HeaderProtectionKey = $key", "RandomTrailers = on")) {
            rejects { Conf.export(source(fields), options) }
        }
    }

    @Test fun sourceSignaturesAreFallbackAndExplicitEditsWin() {
        val p = source("I1 = <b 0xaabb>\nI2 = <r 10>\nI5 = <t>")
        val text = Conf.export(p, options).text
        assertTrue(text.contains("I1 = <b 0xaabb>"))
        assertTrue(text.contains("I2 = <r 10>"))
        assertTrue(text.contains("I5 = <t>"))
        val updated = options.copy(i = listOf("<b 0x1122>", "", "", "", ""))
        val yaml = ProtonStructuredExporter.clash(listOf(p), updated.copy(format = Conf.Format.CLASH)).text
        assertTrue(yaml.contains("i1: \"<b 0x1122>\""))
        assertTrue(yaml.contains("i2: \"<r 10>\""))
        assertTrue(yaml.contains("i5: \"<t>\""))
    }

    @Test fun validatesSignatureTagsAndXrayStaticBytesWithoutTruncation() {
        val valid = "<b 0xaabb><t><r 12><rd 4><rc 2>"
        assertEquals(valid, ProtonAwgValidation.signature(valid, "I1"))
        assertEquals("aabbccdd", ProtonAwgValidation.staticHex("<b 0xaabb> <b 0xccdd>"))
        for (bad in listOf("<b 0x123>", "<r 0>", "<r 65536>", "<r 65535><t>",
            "<r -1>", "<unknown>", "garbage<b 0xaabb>", "<b 0xaabb>trailing")) {
            rejects { ProtonAwgValidation.signature(bad, "I1") }
        }
        rejects { ProtonAwgValidation.staticHex(valid) }
        rejects { ProtonStructuredExporter.xray(source("I2 = <t>"), options.copy(format = Conf.Format.XRAY), 0) }
        val o = options.copy(format = Conf.Format.XRAY, i = listOf("<b 0xaabb><b 0xccdd>", "", "", "", ""))
        val json = JSONObject(ProtonStructuredExporter.xray(source(), o, 0).text)
        val noises = json.getJSONArray("outbounds").getJSONObject(1).getJSONObject("settings").getJSONArray("noises")
        assertEquals("aabbccdd", noises.getJSONObject(0).getString("packet"))
    }

    @Test fun normalizesEnabledAwg3RangesAndIgnoresDisabledOptions() {
        val p = source()
        val selected = options.copy(awg3 = true, awg31 = true,
            ranges = mapOf("RekeyTimeout" to "003-009", "KeepaliveTimeout" to "0-0"))
        val text = Conf.export(p, selected).text
        assertTrue(text.contains("RekeyTimeout = 3-9"))
        assertTrue(text.contains("DisableCookies = on"))
        assertFalse(text.contains("KeepaliveTimeout"))
        val yaml = ProtonStructuredExporter.clash(listOf(p), selected.copy(format = Conf.Format.CLASH)).text
        assertTrue(yaml.contains("rekey-timeout: 3-9"))
        assertTrue(yaml.contains("disable-cookies: true"))
        rejects { Conf.export(p, selected.copy(ranges = mapOf("RekeyTimeout" to "9-3"))) }
        val disabled = selected.copy(awg3 = false, awg31 = false, ranges = mapOf("RekeyTimeout" to "invalid"))
        val plain = Conf.export(p, disabled).text
        assertFalse(plain.contains("RekeyTimeout"))
        assertFalse(plain.contains("DisableCookies"))
    }

    @Test fun wiresockRejectsUnsupportedJunkSize() {
        val o = options.copy(format = Conf.Format.WIRESOCK, junk = Conf.Junk.CUSTOM, jc = 3, jmin = 100, jmax = 1281)
        rejects { Conf.export(source(), o) }
        assertTrue(Conf.export(source(), o.copy(jmax = 1280)).text.contains("Jmax = 1280"))
    }
    @Test fun noJunkOmitsAllJunkFieldsAndKeepsSignatures() {
        val p = source("Jc = 99\nJmin = 100\nJmax = 200")
        val keys = setOf("jc", "jmin", "jmax")
        fun fields(text: String) = text.lineSequence().map {
            it.trim().substringBefore('=').substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
        }.filter { it in keys }.toSet()
        for (format in listOf(Conf.Format.AWG, Conf.Format.WIRESOCK, Conf.Format.CLASH)) {
            fun render(noJunk: Boolean): String {
                val o = options.copy(format = format, noJunk = noJunk)
                return if (format == Conf.Format.CLASH) ProtonStructuredExporter.clash(listOf(p), o).text
                else Conf.export(p, o).text
            }
            val disabled = render(true)
            assertTrue(fields(disabled).isEmpty())
            assertEquals(keys, fields(render(false)))
            assertTrue(disabled.contains(when (format) {
                Conf.Format.AWG -> "I1 = "
                Conf.Format.WIRESOCK -> "Id = "
                else -> "i1:"
            }))
        }
        val o = options.copy(format = Conf.Format.XRAY, noJunk = true)
        fun noises(noJunk: Boolean) = JSONObject(ProtonStructuredExporter.xray(p, o.copy(noJunk = noJunk), 0).text)
            .getJSONArray("outbounds").getJSONObject(1).getJSONObject("settings").getJSONArray("noises")
        assertEquals(1, noises(true).length())
        assertEquals("hex", noises(true).getJSONObject(0).getString("type"))
        assertEquals(4, noises(false).length())
    }

    @Test fun customPaddingHeadersOverrideSourceAndPreserveBlankFields() {
        val p = source("S1 = 12\nS2 = 13\nH1 = 100-199\nH2 = 200")
        val selected = options.copy(paddingHeaders = mapOf("s1" to "0", "s2" to "", "s4" to "17",
            "h1" to "500-599", "h3" to "300"))
        for (format in listOf(Conf.Format.AWG, Conf.Format.WIRESOCK)) {
            val text = Conf.export(p, selected.copy(format = format)).text
            for (line in listOf("S1 = 0", "S2 = 13", "S4 = 17", "H1 = 500-599", "H2 = 200", "H3 = 300"))
                assertTrue(line, text.lineSequence().any { it == line })
        }
        val yaml = ProtonStructuredExporter.clash(listOf(p), selected.copy(format = Conf.Format.CLASH)).text
        assertTrue(yaml.contains("h1: \"500-599\""))
        assertTrue(yaml.contains("s4: 17"))
        rejects { Conf.export(p, selected.copy(paddingHeaders = mapOf("h1" to "199-201"))) }
        rejects { Conf.export(p, selected.copy(paddingHeaders = mapOf("s1" to "-1"))) }
        rejects { ProtonStructuredExporter.xray(p, selected.copy(format = Conf.Format.XRAY), 0) }
        // Hidden editor values must not leak into Xray's normal WireGuard export.
        ProtonStructuredExporter.xray(source(), selected.copy(format = Conf.Format.XRAY), 0)
    }

    @Test fun awg1ModeOmitsSourceAndCustomJunkPaddingAndHeaders() {
        val p = source("Jc = 99\nS1 = 12\nH1 = 100-199\nI1 = <b 0xaabb>")
        val selected = options.copy(paddingHeaders = mapOf("s2" to "15", "h2" to "300"))
        val keys = setOf("jc", "jmin", "jmax") + (1..4).map { "s$it" } + (1..4).map { "h$it" }
        for (format in listOf(Conf.Format.AWG, Conf.Format.CLASH, Conf.Format.WIRESOCK)) {
            fun render(awg1: Boolean): String {
                val o = selected.copy(format = format, noJunk = awg1)
                return if (format == Conf.Format.CLASH) ProtonStructuredExporter.clash(listOf(p), o).text
                    else Conf.export(p, o).text
            }
            fun fields(text: String) = text.lineSequence().map {
                it.trim().substringBefore('=').substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            }.filter { it in keys }.toSet()
            assertTrue(fields(render(true)).isEmpty())
            assertEquals(keys, fields(render(false)))
            if (format != Conf.Format.WIRESOCK) assertTrue(render(true).contains("<b 0xaabb>"))
        }
        rejects { ProtonStructuredExporter.xray(p, selected.copy(format = Conf.Format.XRAY, noJunk = true), 0) }
    }
}
