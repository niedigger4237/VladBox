package io.nekohasekai.sagernet.generator.proton

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtonConfCompatibilityTest {
    private val source = ProtonParser.Source("example.conf", """
        [Interface]
        PrivateKey = fixture-private
        Address = 10.0.0.2/32, fd00::2/128
        DNS = 192.0.2.53
        [Peer]
        # TEST-FREE1
        PublicKey = fixture-public
        PresharedKey = fixture-preshared
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = [2001:db8::1]:51820
    """.trimIndent())

    @Test fun parsesAndExportsAwgWithoutAnExternalIniParser() {
        val original = ProtonParser.parse(source)
        assertEquals("TEST-FREE1", original.name)
        assertEquals("2001:db8::1", original.host)
        assertEquals(listOf("10.0.0.2/32", "fd00::2/128"), original.addresses)
        val output = ProtonConfExporter.export(original, ProtonConfExporter.Options(
            port = 443, defaultI1 = "<b 0x00>"
        ))
        assertTrue(output.text.contains("Endpoint = [2001:db8::1]:443"))
        val restored = ProtonParser.parse(ProtonParser.Source(output.fileName, output.text))
        assertEquals(original.privateKey, restored.privateKey)
        assertEquals(original.publicKey, restored.publicKey)
        assertEquals(original.presharedKey, restored.presharedKey)
        assertEquals(original.addresses, restored.addresses)
        assertEquals(original.dns, restored.dns)
        assertEquals(original.allowedIps, restored.allowedIps)
        assertEquals(original.host, restored.host)
        assertEquals("3", restored.awg["jc"])
    }

    @Test fun rejectsMissingPeerAndInvalidEndpoint() {
        assertTrue(runCatching {
            ProtonParser.parse(source.copy(text = source.text.substringBefore("[Peer]")))
        }.isFailure)
        assertTrue(runCatching {
            ProtonParser.parse(source.copy(text = source.text.replace(":51820", ":65536")))
        }.isFailure)
    }
}
