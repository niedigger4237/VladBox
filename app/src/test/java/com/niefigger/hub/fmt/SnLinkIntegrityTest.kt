package com.niefigger.hub.fmt

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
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

    @Test fun everyRegisteredTypeMatchesItsCurrentSerializerVersion() {
        assertEquals(TypeMap.keys.toSet(), SnProfileSchema.entries.keys.toSet())
        for ((type, schema) in SnProfileSchema.entries) {
            val bean = schema.newBean().apply {
                initializeDefaultValues()
                serverAddress = "example.org"
                serverPort = 443
                name = "Schema fixture"
            }
            if (bean is WireGuardBean) bean.wgTcpByeDpiStrategy = "adaptive"
            val bytes = KryoConverters.serialize(bean)
            val input = com.esotericsoftware.kryo.io.ByteBufferInput(bytes)
            try {
                assertEquals(type, schema.maxVersion, input.readInt())
            } finally {
                input.close()
            }
            assertEquals(type, TypeMap.reversed[com.niefigger.hub.database.ProxyEntity().putBean(bean).type])
        }
    }

    @Test fun wireGuardConditionalVersionsRemainStrictAndRoundTrip() {
        val bean = WireGuardBean().apply {
            initializeDefaultValues()
            serverAddress = "example.org"; serverPort = 443
            wgTransport = "proton_tcp_byedpi"
        }
        assertEquals(13, SnProfileSchema.entries.getValue("wg").maxVersion)
        for ((strategy, version) in listOf("" to 12, "baseline" to 13, "split" to 13, "split_multi" to 13, "adaptive" to 13)) {
            bean.wgTcpByeDpiStrategy = strategy
            val bytes = KryoConverters.serialize(bean)
            val input = com.esotericsoftware.kryo.io.ByteBufferInput(bytes)
            try { assertEquals(version, input.readInt()) } finally { input.close() }
            val restored = parseUniversal(bean.toUniversalLink()) as WireGuardBean
            assertEquals(strategy, restored.wgTcpByeDpiStrategy)
            assertArrayEquals(bytes, KryoConverters.serialize(restored))
            rejects("sn://wg?" + SnPayload.encode(bytes + byteArrayOf(1)))
            rejects("sn://wg:" + base64(bytes.copyOf(bytes.size - 1)))
            val future = bytes.copyOf().apply { for (i in 0..3) this[i] = 127 }
            rejects("sn://wg?" + SnPayload.encode(future))
        }
    }

    @Test fun legacySocksVersionZeroKeepsCredentialsAndDefaults() {
        val bytes = ByteArrayOutputStream().let { out ->
            val buffer = com.esotericsoftware.kryo.io.ByteBufferOutput(out)
            buffer.writeInt(0)
            buffer.writeString("example.org")
            buffer.writeInt(1080)
            buffer.writeString("legacy-user")
            buffer.writeString("legacy-pass")
            buffer.writeInt(1)
            buffer.writeString("Legacy SOCKS")
            buffer.writeString("")
            buffer.writeString("")
            buffer.close()
            out.toByteArray()
        }
        for (link in listOf("sn://socks:" + base64(bytes), "sn://socks?" + SnPayload.encode(bytes))) {
            val bean = parseUniversal(link) as com.niefigger.hub.fmt.socks.SOCKSBean
            assertEquals("legacy-user", bean.username)
            assertEquals("legacy-pass", bean.password)
            assertEquals("Legacy SOCKS", bean.name)
            assertEquals(1080, bean.serverPort.toInt())
            assertEquals(com.niefigger.hub.fmt.socks.SOCKSBean.PROTOCOL_SOCKS5, bean.protocol.toInt())
            assertFalse(bean.sUoT)
            assertEquals("", bean.outboundDialer)
            val restored = parseUniversal(bean.toUniversalLink())
            assertArrayEquals(KryoConverters.serialize(bean), KryoConverters.serialize(restored))
        }
    }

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

    @Test fun bundleBudgetCountsDecompressedMembersNotJustCompressedJson() {
        // Four near-limit members fit; a fifth exceeds the aggregate budget.
        val profile = profile().apply {
            customConfigJson = "x".repeat(SnPayload.MAX_PROFILE_BYTES - 8192)
        }
        val uri = profile.toUniversalLink()
        fun bundle(count: Int): String {
            val nodes = org.json.JSONArray()
            repeat(count) { nodes.put(org.json.JSONObject().put("link", uri)) }
            nodes.put(org.json.JSONObject().put("name", "Chain").put("hops", org.json.JSONArray(listOf(0, 1))))
            val json = org.json.JSONObject().put("version", 1).put("nodes", nodes)
            return PortableChainBundle.PREFIX + SnPayload.encode(json.toString().toByteArray(Charsets.UTF_8))
        }
        assertEquals(4, PortableChainBundle.parse(bundle(4)).beans.size)
        val failure = runCatching { PortableChainBundle.parse(bundle(5)) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message?.contains("total size limit") == true)
    }

    @Test fun invalidSingleSnLinkDoesNotDisappearIntoFallbackParser() = kotlinx.coroutines.runBlocking {
        val valid = profile().toUniversalLink()
        val restored = com.niefigger.hub.group.RawUpdater.parseRaw("\uFEFF" + valid + "\r\n")!!.single()
        assertEquals("Fixture", restored.name)
        val result = runCatching { com.niefigger.hub.group.RawUpdater.parseRaw("sn://vmess?!!!!") }
        assertTrue(result.isFailure)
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
