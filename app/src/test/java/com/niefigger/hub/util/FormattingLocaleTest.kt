package com.niefigger.hub.util

import com.niefigger.hub.fmt.v2ray.VMessBean
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class FormattingLocaleTest {
    @Test
    fun trafficUsesTheSuppliedLocale() {
        val bytes = 1536L
        assertEquals("1.50 KiB", bytes.toBytesString(Locale.US))
        assertEquals("1,50 KiB", bytes.toBytesString(Locale.forLanguageTag("ru")))
    }

    @Test
    fun transportIdentifierIsIndependentOfTheSystemLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val profile = VMessBean().apply {
                type = "QUIC"
                initializeDefaultValues()
            }
            assertEquals("quic", profile.type)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
