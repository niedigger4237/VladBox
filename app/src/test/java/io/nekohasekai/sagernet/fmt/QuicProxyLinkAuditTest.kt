package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria1
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria2
import io.nekohasekai.sagernet.fmt.hysteria.toUri
import io.nekohasekai.sagernet.fmt.tuic.parseTuic
import io.nekohasekai.sagernet.fmt.tuic.toUri
import io.nekohasekai.sagernet.fmt.naive.parseNaive
import io.nekohasekai.sagernet.fmt.naive.toUri
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class QuicProxyLinkAuditTest {
    @Test fun hysteriaPortRangesAndPins() {
        val pin = Base64.getEncoder().encodeToString(ByteArray(32))
        val bean = parseHysteria2("hy2://user:pass@example.org:443,5000-5002?obfs=gecko&obfs-password=mask&minPacketSize=512&maxPacketSize=1200&certificate_public_key_sha256=$pin")
            .apply { initializeDefaultValues() }
        val back = parseHysteria2(bean.toUri()).apply { initializeDefaultValues() }
        assertEquals(bean.serverPorts, back.serverPorts)
        assertEquals("gecko", back.hy2ObfsType)
        assertEquals("512", back.hy2GeckoMin)
        assertEquals("1200", back.hy2GeckoMax)
        assertEquals(bean.quicTlsOptions, back.quicTlsOptions)
        val speed = parseHysteria2("hy2://user@example.org:443?upmbps=10&downmbps=20").apply { initializeDefaultValues() }
        assertEquals(10, speed.uploadMbps.toInt())
        assertEquals(20, speed.downloadMbps.toInt())
        assertFalse(StandardLinkPolicy.supports(speed))
    }

    @Test fun invalidHysteriaOptionsDoNotFallBackToDefaults() {
        for (query in listOf("obfs=gecko", "obfs=unknown&obfs-password=mask", "obfs=none&obfs-password=mask",
            "insecure=1&allowInsecure=0", "mport=5000-4000", "sni=a&sni=b", "upmbps=bad")) {
            assertTrue(query, runCatching { parseHysteria2("hy2://user@example.org:443?$query") }.isFailure)
        }
        for (query in listOf("upmbps=bad", "downmbps=-1", "mport=65536", "protocol=unknown"))
            assertTrue(query, runCatching { parseHysteria1("hysteria://example.org:443?$query") }.isFailure)
    }

    @Test fun tuicFlagsAndPinValidation() {
        val pin = Base64.getEncoder().encodeToString(ByteArray(32))
        val uri = "tuic://00000000-0000-4000-8000-000000000001:pass@example.org:443"
        val bean = parseTuic("$uri?udp_relay_mode=native&zero_rtt_handshake=1&udp_over_stream=true&disable_sni=1&insecure=1&pinSHA256=$pin")
            .apply { initializeDefaultValues() }
        val back = parseTuic(bean.toUri()).apply { initializeDefaultValues() }
        assertTrue(back.reduceRTT)
        assertTrue(back.tuicUdpOverStream)
        assertTrue(back.disableSNI)
        assertTrue(back.allowInsecure)
        assertEquals(bean.quicTlsOptions, back.quicTlsOptions)
        for (query in listOf("pinSHA256=bad", "disable_sni=invalid", "zero_rtt_handshake=1&zero_rtt_handshake=0",
            "udp_relay_mode=quic&udp_over_stream=1", "udp_relay_mode=unknown", "insecure=1&allow_insecure=0"))
            assertTrue(query, runCatching { parseTuic("$uri?$query") }.isFailure)
    }

    @Test fun naiveTransportAndConcurrency() {
        for (scheme in listOf("https", "quic")) {
            val bean = parseNaive("naive+$scheme://user:pass@example.org:5443?insecure-concurrency=4")
            assertEquals(scheme, bean.proto)
            assertEquals(4, parseNaive(bean.toUri()).insecureConcurrency.toInt())
        }
        for (query in listOf("insecure-concurrency=-1", "insecure-concurrency=bad", "sni=a&sni=b"))
            assertTrue(query, runCatching { parseNaive("naive+quic://user:pass@example.org:5443?$query") }.isFailure)
        assertTrue(runCatching { parseNaive("naive+tcp://user:pass@example.org:5443") }.isFailure)
    }
}
