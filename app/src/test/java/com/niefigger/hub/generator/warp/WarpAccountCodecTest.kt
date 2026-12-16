package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import org.bouncycastle.util.encoders.Base64
import org.junit.Assert.*
import org.junit.Test

class WarpAccountCodecTest {
    @Test fun roundTripAndRejectInvalidPayload() {
        val original = WarpAccount(Base64.toBase64String(ByteArray(32) { 8 }),
            Base64.toBase64String(ByteArray(32) { 7 }), "192.0.2.2", "2001:db8::2")
        val encoded = WarpAccountCodec.encode(original)
        try {
            val restored = WarpAccountCodec.decode(encoded)
            assertEquals(original.privateKey, restored.privateKey)
            assertEquals(original.peerPublicKey, restored.peerPublicKey)
            assertEquals(original.ipv4, restored.ipv4)
            assertEquals(original.ipv6, restored.ipv6)
            val bad = String(encoded, Charsets.UTF_8).replace("wireguard", "masque").toByteArray()
            assertThrows(IllegalStateException::class.java) { WarpAccountCodec.decode(bad) }
            assertThrows(IllegalStateException::class.java) { WarpAccountCodec.decode(byteArrayOf(1)) }
        } finally { encoded.fill(0) }
    }
}
