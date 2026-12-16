package com.niefigger.hub.generator.warp

import org.json.JSONObject
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MasqueExporterTest {
    private val keys = MasqueKeys.generate()
    private val peer = MasqueKeys.generate()
    private fun account() = MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
        "172.16.0.2", "2001:db8::2", "162.159.198.2", 443, "device-id", "secret-token")

    @Test fun defaultExportUsesNfCoreH2AndNoRegistrationSecrets() {
        val settings = MasqueExporter.Settings()
        assertEquals(MasqueExporter.Format.NF_CORE, settings.format)
        assertEquals(MasqueExporter.Http.H2, settings.http)
        val output = MasqueExporter.render(account(), settings)
        val node = JSONObject(output.text)
        assertEquals("warp-masque-h2-nf-core.json", output.fileName)
        assertEquals("masque", node.getString("type"))
        assertTrue(node.getBoolean("use_http2"))
        assertFalse(node.optBoolean("auto_http2"))
        assertEquals(MasqueExporter.DEFAULT_NF_H2_ADDRESS, node.getString("address"))
        assertEquals(443, node.getInt("port"))
        assertFalse(node.getJSONObject("tls").getBoolean("insecure"))
        assertFalse(output.text.contains("secret-token"))
        assertFalse(output.text.contains("device-id"))
    }

    @Test fun yamlScalarsNeverEscapeBase64OrCidrSlashes() {
        assertEquals("\"ab/cd+ef=\"", MasqueExporter.yamlScalar("ab/cd+ef="))
        assertEquals("\"172.16.0.2/32\"", MasqueExporter.yamlScalar("172.16.0.2/32"))
        assertEquals("\"2001:db8::2/128\"", MasqueExporter.yamlScalar("2001:db8::2/128"))
    }

    @Test fun mihomoUsesQuicAndH2() {
        for (http in listOf(MasqueExporter.Http.H3, MasqueExporter.Http.H2)) {
            val output = MasqueExporter.render(account(), MasqueExporter.Settings(MasqueExporter.Format.MIHOMO, http))
            assertTrue(output.text.contains("network: " + if (http == MasqueExporter.Http.H2) "h2" else "quic"))
            assertTrue(output.text.contains("ip: \"172.16.0.2/32\""))
            assertFalse(output.text.contains("\\/"))
            assertTrue(output.text.contains("private-key: \"${keys.privateKeyDer}\""))
            assertTrue(output.text.contains("public-key: \"${peer.publicKeyDer}\""))
            assertFalse(output.text.contains("secret-token"))
        }
    }

    @Test fun xrayUsesMasqueTransportAndAlpn() {
        for (http in listOf(MasqueExporter.Http.H3, MasqueExporter.Http.H2)) {
            val output = MasqueExporter.render(account(), MasqueExporter.Settings(MasqueExporter.Format.XRAY, http))
            val node = JSONObject(output.text)
            val stream = node.getJSONObject("streamSettings")
            assertEquals("masque", node.getString("protocol"))
            assertEquals("masque", stream.getString("method"))
            assertFalse(stream.has("network"))
            assertEquals("tls", stream.getString("security"))
            assertEquals(http.name.lowercase(), stream.getJSONObject("tlsSettings").getJSONArray("alpn").getString(0))
            val warp = stream.getJSONObject("masqueSettings").getJSONObject("warp")
            assertEquals(keys.privateKeyDer, warp.getString("privateKey"))
            assertEquals(peer.publicKeyDer, warp.getString("publicKey"))
            assertEquals(2, warp.getJSONArray("address").length())
            assertFalse(output.text.contains("secret-token"))
        }
    }

    @Test fun previewHidesPrivateKeyButRetainsOriginalExport() {
        for (format in MasqueExporter.availableFormats) {
            val output = MasqueExporter.render(account(), MasqueExporter.Settings(format, MasqueExporter.Http.H2))
            assertFalse(output.previewText().contains(keys.privateKeyDer))
            assertTrue(output.previewText().contains("<hidden>"))
            assertTrue(output.previewText().contains(peer.publicKeyDer))
            assertTrue(output.text.contains(keys.privateKeyDer))
            assertEquals(output.text, output.previewText(true))
        }
    }

    @Test fun emitSyntheticFixturesForNativeParserChecks() {
        // CI supplies a private temporary directory; normal unit tests never write exports.
        val dir = System.getenv("WPTOOLKIT_MASQUE_FIXTURES")?.takeIf { it.isNotBlank() }
            ?.let(::File) ?: return
        check(dir.isDirectory || dir.mkdirs())
        val fixture = MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
            "192.0.2.2", "2001:db8::2", "192.0.2.1", 443, "synthetic-device", "synthetic-token")
        for (format in MasqueExporter.availableFormats) {
            for (http in MasqueExporter.allowedHttp(format)) {
                val output = MasqueExporter.render(fixture, MasqueExporter.Settings(format, http,
                    http2Address = "192.0.2.3", http2Port = "8443"))
                assertFalse(output.text.contains("synthetic-token"))
                File(dir, output.fileName).writeText(output.text, Charsets.UTF_8)
            }
        }
    }

    @Test fun nfCoreExportsStaticCredentialsAndIndependentEndpoints() {
        for (http in MasqueExporter.Http.entries) {
            val output = MasqueExporter.render(account(), MasqueExporter.Settings(
                MasqueExporter.Format.NF_CORE, http, "192.0.2.3", "8443"))
            val node = JSONObject(output.text)
            val credentials = node.getJSONObject("credentials")
            assertEquals("masque", node.getString("type"))
            assertEquals(http == MasqueExporter.Http.H2, node.getBoolean("use_http2"))
            assertEquals(if (http == MasqueExporter.Http.H2) "192.0.2.3" else account().server, node.getString("address"))
            assertEquals(if (http == MasqueExporter.Http.H2) 8443 else account().port, node.getInt("port"))
            assertEquals(http == MasqueExporter.Http.AUTO, node.optBoolean("auto_http2"))
            if (http == MasqueExporter.Http.AUTO) {
                assertEquals("192.0.2.3", node.getString("http2_address"))
                assertEquals(8443, node.getInt("http2_port"))
            } else {
                assertFalse(node.has("http2_address"))
                assertFalse(node.has("http2_port"))
            }
            assertEquals(keys.privateKeyDer, credentials.getString("private_key"))
            assertEquals(peer.publicKeyDer, credentials.getString("public_key"))
            assertEquals("172.16.0.2/32", credentials.getString("ipv4"))
            assertEquals("2001:db8::2/128", credentials.getString("ipv6"))
            assertFalse(node.has("profile"))
            assertFalse(node.getJSONObject("tls").getBoolean("insecure"))
            assertFalse(output.text.contains("secret-token"))
            assertFalse(output.text.contains("device-id"))
            assertFalse(output.previewText().contains(keys.privateKeyDer))
        }
    }

    @Test fun defaultSniIsMicrosoftCom() {
        assertEquals("www.microsoft.com", MasqueExporter.Settings().sni)
    }

    @Test fun sniIsPreservedInEveryExportFormatAndTransport() {
        for (format in MasqueExporter.availableFormats) {
            for (http in MasqueExporter.allowedHttp(format)) {
                for (sni in listOf(MasqueExporter.DEFAULT_SNI, "example.com", "consumer-masque.cloudflareclient.com")) {
                    val output = MasqueExporter.render(account(), MasqueExporter.Settings(format, http, sni = sni))
                    when (format) {
                        MasqueExporter.Format.NF_CORE -> {
                            val tls = JSONObject(output.text).getJSONObject("tls")
                            assertEquals(sni, tls.getString("server_name"))
                            assertFalse(tls.getBoolean("insecure"))
                        }
                        MasqueExporter.Format.MIHOMO -> assertTrue(output.text.contains("sni: \"$sni\""))
                        MasqueExporter.Format.XRAY -> assertEquals(sni, JSONObject(output.text)
                            .getJSONObject("streamSettings").getJSONObject("tlsSettings").getString("serverName"))
                    }
                    assertTrue(output.text.contains(keys.privateKeyDer))
                    assertTrue(output.text.contains(peer.publicKeyDer))
                }
            }
        }
    }

    @Test fun invalidSniIsRejectedBeforeRegistration() {
        for (sni in listOf("", "https://example.com", "example.com:443", "192.0.2.1",
            "example..com", "-example.com", "example.com\nfoo", "a".repeat(64) + ".com")) {
            assertThrows(IllegalArgumentException::class.java) {
                MasqueExporter.validate(MasqueExporter.Settings(sni = sni))
            }
        }
    }

    @Test fun autoIsOnlyAvailableForNfCoreAndEndpointsAreValidated() {
        for (format in listOf(MasqueExporter.Format.MIHOMO, MasqueExporter.Format.XRAY)) {
            assertFalse(MasqueExporter.Http.AUTO in MasqueExporter.allowedHttp(format))
            assertThrows(IllegalArgumentException::class.java) {
                MasqueExporter.render(account(), MasqueExporter.Settings(format, MasqueExporter.Http.AUTO))
            }
        }
        for ((address, port) in listOf("bad" to "443", "192.0.2.3/32" to "443",
            "192.0.2.3" to "0", "192.0.2.3" to "65536", "169.254.1.2" to "443")) {
            assertThrows(IllegalArgumentException::class.java) {
                MasqueExporter.render(account(), MasqueExporter.Settings(MasqueExporter.Format.NF_CORE,
                    MasqueExporter.Http.AUTO, address, port))
            }
        }
    }
}
