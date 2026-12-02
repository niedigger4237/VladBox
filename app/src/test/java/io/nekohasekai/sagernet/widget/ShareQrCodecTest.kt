package io.nekohasekai.sagernet.widget

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.ReaderException
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.parseUniversal
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.XrayJsonExport
import org.json.JSONObject
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.junit.Assert.*
import org.junit.Test

class ShareQrCodecTest {
    private fun bitmap(text: String, size: Int): BinaryBitmap {
        val matrix = ShareQrCodec.encode(text, size)
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix.get(i % matrix.width, i / matrix.width)) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        return BinaryBitmap(HybridBinarizer(RGBLuminanceSource(matrix.width, matrix.height, pixels)))
    }

    private fun roundTrip(text: String, size: Int = 800): String =
        MultiFormatReader().decode(bitmap(text, size)).text

    /** Verify the actual production raster, including the normal detector.
     * No pure-symbol fallback is accepted as a passing detector test. */
    private fun verifyQr(text: String, label: String): String {
        try {
            val image = bitmap(text, 800)
            val pure = QRCodeReader().decode(image, mapOf(DecodeHintType.PURE_BARCODE to true)).text
            assertEquals("$label: pure-symbol payload", text, pure)
            val detected = QRCodeReader().decode(image).text
            assertEquals("$label: detector payload", text, detected)
            return detected
        } catch (e: ReaderException) {
            throw AssertionError("$label: QR decode failed", e)
        } catch (e: IllegalArgumentException) {
            throw AssertionError("$label: QR generation failed", e)
        }
    }

    @Test fun productionMenuPayloadUsesExplicitFormatWithoutFallback() {
        val bean = VMessBean().apply {
            alterId = -1
            uuid = "00000000-0000-4000-8000-000000000001"
            serverAddress = "example.org"; serverPort = 443
            name = "Профиль"; security = "tls"; sni = "example.org"
            initializeDefaultValues()
        }
        val entity = ProxyEntity().putBean(bean)
        for (format in ProfileQrPayload.Format.values()) {
            assertTrue(format.name, ProfileQrPayload.supports(entity, format))
            val expected = when (format) {
                ProfileQrPayload.Format.STANDARD -> entity.toStdLink()
                ProfileQrPayload.Format.SN -> bean.toUniversalLink()
                ProfileQrPayload.Format.XRAY_MODERN -> XrayJsonExport.build(bean, XrayJsonExport.Format.MODERN).toString()
                ProfileQrPayload.Format.XRAY_LEGACY -> XrayJsonExport.build(bean, XrayJsonExport.Format.LEGACY).toString()
            }
            assertEquals(format.name, expected, verifyQr(ProfileQrPayload.build(entity, format), format.name))
        }
        bean.enableMux = true
        assertFalse(ProfileQrPayload.supports(entity, ProfileQrPayload.Format.STANDARD))
        assertTrue(runCatching { ProfileQrPayload.build(entity, ProfileQrPayload.Format.STANDARD) }.isFailure)
        assertEquals(bean.toUniversalLink(), ProfileQrPayload.build(entity, ProfileQrPayload.Format.SN))
    }

    @Test fun productionQrFormatAvailabilityForAwgAndHysteria() {
        val awg = ProxyEntity().putBean(WireGuardBean().apply {
            initializeDefaultValues(); awgJc = 3
        })
        assertEquals(setOf(ProfileQrPayload.Format.SN), ProfileQrPayload.Format.values()
            .filter { ProfileQrPayload.supports(awg, it) }.toSet())
        val hysteria = ProxyEntity().putBean(HysteriaBean().apply {
            initializeDefaultValues(); protocolVersion = 2
        })
        assertTrue(ProfileQrPayload.supports(hysteria, ProfileQrPayload.Format.XRAY_MODERN))
        assertFalse(ProfileQrPayload.supports(hysteria, ProfileQrPayload.Format.XRAY_LEGACY))
        val chain = ProxyEntity(id = 3).putBean(io.nekohasekai.sagernet.fmt.internal.ChainBean().apply {
            initializeDefaultValues(); proxies = listOf(1L, 2L)
        })
        assertEquals(setOf(ProfileQrPayload.Format.SN), ProfileQrPayload.Format.values()
            .filter { ProfileQrPayload.supports(chain, it) }.toSet())
    }

    @Test fun representativeStandardPayloads() {
        val payloads = listOf(
            "vless://00000000-0000-4000-8000-000000000001@example.org:443?type=xhttp&security=reality#Тест",
            "vmess://eyJ2IjoiMiJ9", "trojan://test@example.org:443", "trojan-go://test@example.org:443",
            "ss://YWVzLTI1Ni1nY206dGVzdA@example.org:443", "socks4://example.org:1080",
            "socks4a://example.org:1080", "socks5://example.org:1080", "https://example.org:443",
            "hysteria://example.org:443?auth=test", "hy2://test@example.org:443",
            "tuic://test:password@example.org:443", "naive+quic://test:password@example.org:443",
            "mierus://test:password@example.org?port=443&protocol=TCP&profile=Test",
            "anytls://test@example.org:443")
        payloads.forEachIndexed { index, payload ->
            verifyQr(payload, "Standard ${payload.substringBefore("://")} #$index")
        }
    }

    @Test fun universalLinksForAllShareableBeanTypes() {
        val beans: List<AbstractBean> = listOf(
            SOCKSBean(), HttpBean(), ShadowsocksBean(),
            VMessBean(), VMessBean().apply { alterId = -1; type = "xhttp" },
            TrojanBean(), TrojanGoBean(), MieruBean(), NaiveBean(),
            HysteriaBean().apply { protocolVersion = 1 }, HysteriaBean().apply { protocolVersion = 2 },
            SSHBean(), WireGuardBean(), WireGuardBean().apply { awgJc = 3 },
            TuicBean(), ShadowTLSBean(), AnyTLSBean(), ConfigBean()
        )
        beans.forEachIndexed { i, bean ->
            bean.name = "Профиль $i"
            bean.serverAddress = "example.org"
            bean.serverPort = 443
            bean.initializeDefaultValues()
            assertTrue(ProxyEntity().putBean(bean).haveLink())
            val decoded = parseUniversal(verifyQr(bean.toUniversalLink(),
                "SN Link ${bean.javaClass.simpleName} #$i"))
            assertEquals(bean.javaClass, decoded.javaClass)
            assertEquals(bean.name, decoded.name)
            assertEquals(bean.serverAddress, decoded.serverAddress)
            assertEquals(bean.serverPort, decoded.serverPort)
        }
    }

    @Test fun compactXrayJsonQrForSupportedProtocols() {
        val profiles = listOf(
            "vless" to VMessBean().apply {
                alterId = -1
                uuid = "00000000-0000-4000-8000-000000000001"
                type = "xhttp"
                security = "tls"
                realityPubKey = "test-key"
                realityShortId = "abcd"
                utlsFingerprint = "firefox"
                sni = "example.net"
                xhttpMode = "stream-one"
                path = "/"
            },
            "vmess" to VMessBean().apply { uuid = "00000000-0000-4000-8000-000000000001" },
            "trojan" to TrojanBean().apply { password = "test" },
            "shadowsocks" to ShadowsocksBean().apply { password = "test" },
            "socks" to SOCKSBean(),
            "http" to HttpBean(),
            "wireguard" to WireGuardBean().apply {
                // Xray export now validates 32-byte WireGuard keys.
                privateKey = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
                peerPublicKey = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { (it + 33).toByte() })
                localAddress = "10.0.0.2/32"
            },
            "hysteria" to HysteriaBean().apply {
                protocolVersion = 2; serverPorts = "443"; authPayload = "test"
            }
        )
        for ((protocol, bean) in profiles) {
            bean.serverAddress = "example.org"
            bean.serverPort = 443
            bean.initializeDefaultValues()
            assertTrue(protocol, XrayJsonExport.supports(bean))
            val payload = XrayJsonExport.build(bean).toString()
            val decoded = roundTrip(payload)
            assertEquals(payload, decoded)
            val json = JSONObject(decoded)
            assertTrue(protocol, listOf("inbounds", "outbounds", "routing").all { json.has(it) })
            assertEquals(protocol, json.getJSONArray("outbounds")
                .getJSONObject(0).getString("protocol"))
        }
    }

    @Test fun mieruFinderPatternRegression() {
        val payload = "mierus://test:password@example.org?port=443&protocol=TCP&profile=Test"
        for (size in listOf(320, 480, 800)) {
            assertEquals("Mieru at ${size}px", payload,
                QRCodeReader().decode(bitmap(payload, size)).text)
        }
    }

    @Test fun actualReturnedRasterKeepsQuietZoneAndDecodesAtSmallSizes() {
        val payload = "vless://example.org?pqv=" + "a".repeat(2603)
        for (size in listOf(120, 240, 320, 480, 800)) {
            val matrix = ShareQrCodec.encode(payload, size)
            assertTrue(matrix.width >= size)
            assertTrue(matrix.width >= 12)
            for (i in 0 until matrix.width) {
                for (margin in 0 until 12) {
                    assertFalse(matrix.get(i, margin))
                    assertFalse(matrix.get(i, matrix.height - 1 - margin))
                    assertFalse(matrix.get(margin, i))
                    assertFalse(matrix.get(matrix.width - 1 - margin, i))
                }
            }
            assertEquals(payload, roundTrip(payload, size))
        }
    }

    @Test fun realisticMldsa65PayloadAndOversizedLinksAreNotTruncated() {
        val key = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            ByteArray(1952).also { java.util.Random(65).nextBytes(it) })
        val payload = "vless://00000000-0000-4000-8000-000000000001@example.org:443?type=xhttp&security=reality&pbk=fixture&pqv=$key"
        assertEquals(2603, key.length)
        assertEquals(payload, roundTrip(payload))
        val large = ConfigBean().apply {
            initializeDefaultValues()
            config = java.util.Base64.getEncoder().encodeToString(
                ByteArray(8192).also { java.util.Random(77).nextBytes(it) })
        }
        val uri = large.toUniversalLink()
        assertEquals(large.config, (parseUniversal(uri) as ConfigBean).config)
        assertTrue(runCatching { ShareQrCodec.encode(uri, 800) }.isFailure)
        assertTrue(runCatching { ShareQrCodec.encode("界".repeat(2000), 800) }.isFailure)
        assertTrue(runCatching { ShareQrCodec.encode("1".repeat(7090), 800) }.isFailure)
    }

    @Test fun denseCodeUsesFullMatrixAndOversizedCodeFails() {
        val dense = "vless://example.org?pqv=" + "a".repeat(2603)
        val matrix = ShareQrCodec.encode(dense, 120)
        assertTrue(matrix.width > 120)
        assertEquals(dense, roundTrip(dense, 120))
        assertEquals(dense, roundTrip(dense))
        assertTrue(runCatching { ShareQrCodec.encode("a".repeat(5000), 800) }.isFailure)
    }
}
