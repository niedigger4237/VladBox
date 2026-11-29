package io.nekohasekai.sagernet.widget

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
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

    /** Check the exact generated symbol separately from finder-pattern detection.
     * A camera can sample the same symbol at different pixel/module ratios.
     * Still require the regular QR detector to succeed at a representative size. */
    private fun verifyQr(text: String, label: String): String {
        val pure = try {
            QRCodeReader().decode(bitmap(text, 800), mapOf(DecodeHintType.PURE_BARCODE to true)).text
        } catch (e: Exception) {
            throw AssertionError("$label: generated QR cannot be decoded in pure-symbol mode", e)
        }
        assertEquals("$label: pure-symbol payload", text, pure)
        for (size in listOf(800, 480, 320)) {
            try {
                val detected = QRCodeReader().decode(bitmap(text, size),
                    mapOf(DecodeHintType.TRY_HARDER to true)).text
                assertEquals("$label: detector payload at ${size}px", text, detected)
                return detected
            } catch (_: NotFoundException) {
                // Retry a different pixel/module ratio, not a different payload.
            }
        }
        throw AssertionError("$label: QR detector could not locate symbol at 800, 480 or 320 px")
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
                privateKey = "test"; peerPublicKey = "test"; localAddress = "10.0.0.2/32"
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
            assertEquals(protocol, JSONObject(decoded).getJSONArray("outbounds")
                .getJSONObject(0).getString("protocol"))
        }
    }

    @Test fun denseCodeUsesFullMatrixAndOversizedCodeFails() {
        val dense = "vless://example.org?pqv=" + "a".repeat(2603)
        val matrix = ShareQrCodec.encode(dense, 120)
        assertTrue(matrix.width > 120)
        assertEquals(dense, roundTrip(dense))
        assertTrue(runCatching { ShareQrCodec.encode("a".repeat(5000), 800) }.isFailure)
    }
}
