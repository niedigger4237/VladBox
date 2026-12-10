package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtonConfCompatibilityTest {
    private val source = ProtonParser.Source("example.conf", """
        [Interface]
        PrivateKey = AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=
        Address = 10.0.0.2/32, fd00::2/128
        DNS = 192.0.2.53
        [Peer]
        # TEST-FREE1
        PublicKey = AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=
        PresharedKey = AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM=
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

    @Test fun structuredFormatsPreserveEndpointAndKeys() {
        val options = ProtonConfExporter.Options(port = 443, defaultI1 = "<b 0x00>")
        val clash = ProtonStructuredExporter.convert(listOf(source),
            options.copy(format = ProtonConfExporter.Format.CLASH))
        assertTrue(clash.errors.isEmpty())
        val yaml = clash.outputs.single()
        assertEquals("clash-config.yaml", yaml.fileName)
        assertTrue(yaml.text.contains("server: \"2001:db8::1\""))
        assertTrue(yaml.text.contains("private-key: \"AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=\""))

        val xray = ProtonStructuredExporter.convert(listOf(source),
            options.copy(format = ProtonConfExporter.Format.XRAY))
        assertTrue(xray.errors.isEmpty())
        val json = org.json.JSONObject(xray.outputs.single().text)
        val wireguard = json.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("wireguard", wireguard.getString("protocol"))
        val settings = wireguard.getJSONObject("settings")
        assertEquals("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", settings.getString("secretKey"))
        val peer = settings.getJSONArray("peers").getJSONObject(0)
        assertEquals("[2001:db8::1]:443", peer.getString("endpoint"))
        assertEquals("AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=", peer.getString("publicKey"))
    }

    @Test fun batchReportsInvalidFilesAndDeduplicatesNames() {
        val invalid = ProtonParser.Source("invalid.conf", "[Interface]")
        val sameName = source.copy(text = source.text.replace(":51820", ":51821"))
        val batch = ProtonStructuredExporter.convert(listOf(source, invalid, sameName),
            ProtonConfExporter.Options(defaultI1 = "<b 0x00>"))
        assertEquals(1, batch.errors.size)
        assertTrue(batch.errors.single().startsWith("invalid.conf:"))
        assertEquals(2, batch.outputs.size)
        assertEquals(2, batch.outputs.map { it.fileName }.toSet().size)
    }
}
