package com.niefigger.hub.generator

import com.niefigger.hub.generator.proton.ProtonParser
import com.niefigger.hub.config.wireguard.ProtonConfExporter
import com.niefigger.hub.generator.proton.ProtonPresets
import com.niefigger.hub.generator.warp.WarpGenerator
import com.niefigger.hub.generator.warp.WarpPresets
import com.niefigger.hub.generator.warp.WarpRegistration
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class GeneratorRegressionTest {
    private fun asset(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) { "Missing test asset: $name" }
            .bufferedReader().use { it.readText() }

    @Test fun warpAwgUsesCanonicalPresetsAndUserNetworkOptions() {
        val generator = WarpGenerator(::asset)
        val settings = WarpGenerator.Settings(
            endpointMode = WarpPresets.EndpointMode.CUSTOM,
            customEndpoint = "192.0.2.1:2408",
            ipv6 = false, mtu = 1300, keepalive = 25, noJunk = true
        )
        val account = WarpRegistration.Account("test-private", "test-public", "192.0.2.2/32", "2001:db8::2/128")
        val out = generator.render(account, generator.presets.newSeed(Random(42)), settings)
        assertTrue(out.fileName.endsWith(".conf"))
        assertTrue(out.text.contains("PrivateKey = test-private"))
        assertTrue(out.text.contains("Endpoint = 192.0.2.1:2408"))
        assertTrue(out.text.contains("MTU = 1300"))
        assertTrue(out.text.contains("PersistentKeepalive = 25"))
        for (key in listOf("Jc", "Jmin", "Jmax")) {
            assertFalse(out.text.lineSequence().any { it.startsWith("$key =") })
        }
        assertTrue(out.text.contains("I1 = "))
        assertFalse(out.text.contains("2001:db8::2"))
        assertFalse(out.text.contains("::/0"))
    }

    @Test fun protonPreservesKeysAndHandlesIpv6Endpoint() {
        val source = ProtonParser.Source("sample.conf", """
            [Interface]
            PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=
            Address = 192.0.2.2/32
            DNS = 192.0.2.53
            [Peer]
            PublicKey = CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg=
            PresharedKey = CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk=
            AllowedIPs = 0.0.0.0/0
            Endpoint = [2001:db8::1]:51820
        """.trimIndent())
        val config = ProtonParser.parse(source)
        val options = ProtonPresets(::asset).defaults().copy(port = 443)
        val output = ProtonConfExporter.export(config, options)
        assertEquals("sample.conf", output.fileName)
        assertTrue(output.text.contains("PrivateKey = BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc="))
        assertTrue(output.text.contains("PublicKey = CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg="))
        assertTrue(output.text.contains("PresharedKey = CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk="))
        assertTrue(output.text.contains("Endpoint = [2001:db8::1]:443"))
        assertTrue(output.text.contains("I1 = "))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMissingPeer() {
        ProtonParser.parse(ProtonParser.Source("invalid.conf", "[Interface]\nPrivateKey = test"))
    }

    @Test fun protonFormatSelectionPreservesAllCustomParameters() {
        val presets = ProtonPresets(::asset)
        val initial = presets.defaults().copy(junk = ProtonConfExporter.Junk.CUSTOM,
            jc = 7, jmin = 12, jmax = 34,
            paddingHeaders = mapOf("s1" to "12", "h1" to "100-199"),
            i = listOf("<b 0xaabb>", "<r 3>", "<t>", "<rd 4>", "<rc 2>"))
        var current = initial
        for (format in ProtonConfExporter.Format.entries + initial.format) {
            current = presets.selectFormat(current, format)
            assertEquals(initial.copy(format = format), current)
        }
    }

    @Test fun protonI1ActionsDoNotClearOtherSignatures() {
        val presets = ProtonPresets(::asset)
        val initial = presets.defaults().copy(i = listOf("", "<r 3>", "<t>", "<rd 4>", "<rc 2>"))
        val random = presets.randomI1(initial, Random(42))
        assertTrue(random.i.first().isNotBlank())
        assertEquals(initial.i.drop(1), random.i.drop(1))
        val domain = presets.domainI1(initial, "example.com")
        assertTrue(domain.i.first().isNotBlank())
        assertEquals(initial.i.drop(1), domain.i.drop(1))
    }

    @Test fun protonEditorStartsWithAwg1DisableSwitchOff() {
        val options = ProtonPresets(::asset).defaults()
        assertFalse(options.noJunk)
        assertFalse(ProtonPresets(::asset).selectFormat(options, ProtonConfExporter.Format.CLASH).noJunk)
    }
}
