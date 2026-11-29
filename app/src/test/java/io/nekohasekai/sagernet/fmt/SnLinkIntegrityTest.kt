package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class SnLinkIntegrityTest {
    private fun profile() = VMessBean().apply {
        serverAddress = "example.org"; serverPort = 443; name = "Fixture"
        alterId = -1; uuid = "00000000-0000-4000-8000-000000000001"
        security = "tls"; enableMux = true; initializeDefaultValues()
    }

    private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun compressed(bytes: ByteArray): ByteArray = ByteArrayOutputStream().let { out ->
        DeflaterOutputStream(out).use { it.write(bytes) }
        out.toByteArray()
    }
    private fun rejects(link: String) = assertTrue(runCatching { parseUniversal(link) }.isFailure)

    @Test fun modernAndLegacyLinksPreserveProfile() {
        val original = profile()
        val bytes = KryoConverters.serialize(original)
        for (link in listOf(original.toUniversalLink(), "sn://vmess:" + base64(bytes))) {
            val restored = parseUniversal(link) as VMessBean
            assertArrayEquals(bytes, KryoConverters.serialize(restored))
        }
    }

    @Test fun truncatedOrTrailingCompressedDataRejected() {
        val z = compressed(KryoConverters.serialize(profile()))
        rejects("sn://vmess?" + base64(z.copyOf(z.size - 1)))
        rejects("sn://vmess?" + base64(z + byteArrayOf(1)))
        rejects("sn://vmess?" + base64(z + z))
        rejects("sn://vmess?!!!!")
        rejects("sn://unknown?" + base64(z))
    }

    @Test fun strictKryoRejectsTruncationTrailingAndUnknownVersions() {
        val bytes = KryoConverters.serialize(profile())
        rejects("sn://vmess:" + base64(bytes.copyOf(bytes.size - 1)))
        rejects("sn://vmess?" + SnPayload.encode(bytes + byteArrayOf(1)))
        val future = bytes.copyOf().apply { for (i in 0..3) this[i] = 127 }
        rejects("sn://vmess?" + SnPayload.encode(future))
    }

    @Test fun boundedDecompressionAndExport() {
        val huge = ByteArray(SnPayload.MAX_PROFILE_BYTES + 1)
        assertTrue(runCatching { SnPayload.decode(base64(compressed(huge)), true) }.isFailure)
        assertTrue(runCatching { SnPayload.encode(huge) }.isFailure)
        val allowed = ByteArray(SnPayload.MAX_PROFILE_BYTES)
        assertArrayEquals(allowed, SnPayload.decode(SnPayload.encode(allowed), true))
    }

    @Test fun subscriptionRoundTripAndCorruption() {
        val group = ProxyGroup(type = GroupType.SUBSCRIPTION, name = "Fixture",
            subscription = SubscriptionBean().apply { link = "https://example.org/sub"; initializeDefaultValues() })
        val data = group.toUniversalLink().substringAfter('?')
        val back = parseUniversalSubscription(data)
        assertEquals(group.name, back.name)
        assertEquals(group.subscription!!.link, back.subscription!!.link)
        assertFalse(group.export)
        assertFalse(back.export)
        val bytes = Base64.getUrlDecoder().decode(data)
        assertTrue(runCatching { parseUniversalSubscription(base64(bytes.copyOf(bytes.size - 1))) }.isFailure)
    }
}
