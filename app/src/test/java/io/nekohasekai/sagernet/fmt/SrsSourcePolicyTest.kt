package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class SrsSourcePolicyTest {
    @Test fun providerCatalogIsExplicit() {
        assertEquals("https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-ru.srs",
            SrsSourcePolicy.providerUrl(0, "geoip-ru.srs"))
        assertEquals("RunetFreedom", SrsSourcePolicy.label(
            requireNotNull(SrsSourcePolicy.providerUrl(5, "geosite-category-ru.srs"))))
        assertNull(SrsSourcePolicy.providerUrl(5, "geosite-google.srs"))
        assertNull(SrsSourcePolicy.providerUrl(0, "geosite-ru-suffixes.srs"))
        assertNull(SrsSourcePolicy.providerUrl(2, "geoip-ru.srs"))
        assertNull(SrsSourcePolicy.providerUrl(0, "../geoip-ru.srs"))
    }

    @Test fun exactRecordedSourceIsNeverExpanded() {
        val endpoint = "https://example.org/download?id=10"
        assertEquals(endpoint, SrsSourcePolicy.exact(endpoint))
        assertEquals("https://example.org/rules/geoip-custom.srs",
            SrsSourcePolicy.resolve("https://example.org/rules/", "geoip-custom.srs"))
        assertEquals("https://example.org/get?file=geoip-custom.srs",
            SrsSourcePolicy.resolve("https://example.org/get?file={name}", "geoip-custom.srs"))
        assertEquals("https://example.org/list.srs?v=2",
            SrsSourcePolicy.resolve("https://example.org/list.srs?v=2", "geoip-custom.srs"))
        for (invalid in listOf("http://example.org/list.srs", "https://user@example.org/list.srs",
            "https://example.org/list.srs#fragment", "https://example.org:99999/list.srs")) {
            assertTrue(runCatching { SrsSourcePolicy.exact(invalid) }.isFailure)
        }
        assertTrue(runCatching { SrsSourcePolicy.resolve(endpoint, "geoip-custom.srs") }.isFailure)
    }

    @Test fun providerDownloadNeverOverwritesUnrelatedOrUnknownSource() {
        val official = requireNotNull(SrsSourcePolicy.providerUrl(0, "geosite-category-ru.srs"))
        val runet = requireNotNull(SrsSourcePolicy.providerUrl(5, "geosite-category-ru.srs"))
        assertTrue(SrsSourcePolicy.mayDownload(false, null, runet))
        assertTrue(SrsSourcePolicy.mayDownload(true, runet, runet))
        assertFalse(SrsSourcePolicy.mayDownload(true, official, runet))
        assertFalse(SrsSourcePolicy.mayDownload(true, null, runet))
        assertFalse(SrsSourcePolicy.mayDownload(true, "https://example.org/custom.srs", official))
    }

    @Test fun detectionExcludesLocalAndCustomSlots() {
        assertTrue(SrsSourcePolicy.candidates("geosite-ru-suffixes.srs").isEmpty())
        assertTrue(SrsSourcePolicy.candidates("geoip-custom.srs").isEmpty())
        assertTrue(SrsSourcePolicy.candidates("geosite-custom.srs").isEmpty())
        assertEquals(2, SrsSourcePolicy.candidates("geosite-category-ru.srs").size)
        assertEquals(2, SrsSourcePolicy.candidates("geoip-ru.srs").size)
        assertNull(SrsSourcePolicy.providerUrl(5, "geoip-ru.srs"))
        assertNotNull(SrsSourcePolicy.assignmentUrl(5, "geoip-ru.srs"))
        assertEquals(1, SrsSourcePolicy.candidates("geosite-google.srs").size)
        assertTrue(SrsSourcePolicy.candidates("custom.srs").isEmpty())
    }
}
