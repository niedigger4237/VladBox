package com.niefigger.hub.util.logging

import org.junit.Assert.*
import org.junit.Test

class LogRedactorTest {
    @Test fun encodedSubscriptionWrappersAndDeviceHeaders() {
        for (value in listOf("happ://add/https%3A%2F%2Fexample.invalid%2Fsentinel",
            "INCY://import/https%3a%2f%2fexample.invalid%2fsentinel", "happ://crypt5/sentinel",
            "X-HWID: sentinel", "X-Device-Model: sentinel", "X-HWID:\nsentinel")) {
            assertFalse(LogRedactor.text("Failed: $value").contains("sentinel"))
        }
    }

    @Test fun hidesCredentialAssignmentsAndOpaqueValues() {
        val secret = "example-secret-123"
        for (key in listOf("private_key", "PrivateKey", "PresharedKey", "flowMetadataToken", "password", "secret", "Authorization", "client_secret", "refreshToken", "short_id")) {
            assertFalse(LogRedactor.text("""{"$key":"$secret"}""").contains(secret))
        }
        assertFalse(LogRedactor.text("Bearer $secret").contains(secret))
        assertFalse(LogRedactor.text("hysteria2://$secret@example.org:443").contains(secret))
        assertFalse(LogRedactor.text("https://example.org/sub/$secret").contains(secret))
        assertFalse(LogRedactor.text("peer 01234567-89ab-cdef-0123-456789abcdef").contains("01234567"))
        assertFalse(LogRedactor.text("key AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=").contains("AAAAAAAA"))
    }

    @Test fun preservesRoutingAndHandshakeDiagnostics() {
        val text = "AWG handshake: authenticated response received\nip route 192.168.43.0/24 dev wlan2\nROOT TUN: MTU=9000"
        assertEquals(text, LogRedactor.text(text))
    }

    @Test fun hidesShortCredentialContinuationsAndEscapedAssignments() {
        val stream = LogRedactor.Stream()
        assertFalse(stream.redact("password:").contains("password:"))
        stream.redact("")
        assertFalse(stream.redact("tiny-value").contains("tiny-value"))
        assertEquals("connected", stream.redact("connected"))
        for (key in listOf("authentication", "authKey", "access_key", "registrationKey", "license")) {
            assertFalse(LogRedactor.text("$key: tiny-value").contains("tiny-value"))
        }
        assertFalse(LogRedactor.text("""{\"password\":\"tiny-value\"}""").contains("tiny-value"))
    }

    @Test fun hidesMieruSimpleShareLink() {
        val link = "mierus://user:short-secret@example.org?profile=test&port=443&protocol=TCP"
        val result = LogRedactor.text("Imported " + link)
        assertFalse(result.contains("short-secret"))
        assertFalse(result.contains("example.org"))
    }

    @Test fun hidesMultilinePrivateKey() {
        val s = LogRedactor.Stream()
        assertFalse(s.redact("-----BEGIN PRIVATE KEY-----").contains("BEGIN PRIVATE"))
        assertFalse(s.redact("short-secret").contains("short-secret"))
        s.redact("-----END PRIVATE KEY-----")
        assertEquals("connected", s.redact("connected"))
    }

    @Test fun removesCoreColorTokensFromEscapedAndLegacyLogLines() {
        val expected = "INFO[0000] [2611235143 0ms] router: local status"
        val colored = "\u001b[36mINFO\u001b[0m[0000] [\u001b[38;5;87m2611235143\u001b[0m 0ms] router: local status"
        val legacy = colored.replace("\u001b", "")
        assertEquals(expected, LogRedactor.line(colored))
        assertEquals(expected, LogRedactor.text(colored))
        assertEquals(expected, LogRedactor.text(legacy))
        assertEquals("WARN[0007] local status", LogRedactor.text("\u009b33mWARN\u009b0m[0007] local status"))
        assertEquals("ordinary message [36m [0m", LogRedactor.text("ordinary message [36m [0m"))
    }

    @Test fun redactsCredentialMarkersSeparatedByColorCodes() {
        val colored = "\u001b[36mINFO\u001b[0m[0000] pass\u001b[31mword\u001b[0m: tiny-value"
        assertFalse(LogRedactor.line(colored).contains("tiny-value"))
        assertFalse(LogRedactor.text(colored).contains("tiny-value"))
        assertFalse(LogRedactor.text(colored.replace("\u001b", "")).contains("tiny-value"))
        val stream = LogRedactor.Stream()
        stream.redact("private\u001b[38;5;12m_key\u001b[0m:")
        assertFalse(stream.redact("short-value").contains("short-value"))
        assertEquals("INFO[0000] connected", stream.redact("\u001b[36mINFO\u001b[0m[0000] connected"))
    }

    @Test fun styledPrivateKeyMarkersRemainRedactedAcrossLines() {
        val stream = LogRedactor.Stream()
        assertFalse(stream.redact("-----BEGIN PRIVATE\u001b[1m KEY-----").contains("BEGIN PRIVATE"))
        assertFalse(stream.redact("short-key-data").contains("short-key-data"))
        stream.redact("-----END PRIVATE\u001b[0m KEY-----")
        assertEquals("connected", stream.redact("connected"))
    }
}
