package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.config.wireguard.WarpConfExporter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WarpExportTest {
    private fun asset(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    private val generator = WarpGenerator(::asset)
    private val seed = generator.presets.newSeed(Random(42))
    private val account = WarpAccount("test-private", "test-public", "192.0.2.2", "2001:db8::2")
    private val settings = WarpGenerator.Settings(
        endpointMode = WarpPresets.EndpointMode.CUSTOM,
        customEndpoint = "[2001:db8::1]:443",
        dnsId = "google",
        mtu = 1400,
        keepalive = 25,
        noJunk = true,
        awg3Enabled = true,
        awg31Enabled = true,
        randomTrailers = true,
        disableCookies = true
    )

    @Test fun awgPreservesSelectedNetworkAndObfuscationOptions() {
        for (variant in WarpConfExporter.Variant.entries) {
            val output = generator.render(account, seed, settings.copy(variant = variant, domain = "example.com"))
            assertTrue(output.fileName.endsWith(".conf"))
            for (line in listOf("Address = 192.0.2.2/32, 2001:db8::2/128",
                "Endpoint = [2001:db8::1]:443", "PrivateKey = test-private", "PublicKey = test-public",
                "MTU = 1400", "PersistentKeepalive = 25", "I1 = ",
                "ContentPaddingAddition = 27-97", "RandomTrailers = on", "DisableCookies = on")) {
                assertTrue("Missing: $line", output.text.contains(line))
            }
        }
    }

    @Test fun nativeAwgExportsAndImportsAllSixProfiles() {
        for (profile in com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg.Profile.entries) {
            val selected = settings.copy(nativeProfile = profile, domain = "example.com",
                i = listOf("", "<r 8>", "", "", "<t>"))
            val rendered = generator.renderForEdit(account, seed, selected)
            val out = rendered.output
            val bean = com.niefigger.hub.fmt.wireguard.WireGuardConf.parse(out.text)
            assertTrue(out.fileName.startsWith("WARP-NF-"))
            assertEquals(profile.protocol, bean.awgIp)
            assertEquals(profile.browser, bean.awgIb)
            val domain = if (profile.protocol == "stun") "" else "example.com"
            assertEquals(domain, bean.awgId)
            assertEquals(domain, rendered.editorSettings.domain)
            assertEquals("", bean.awgI1)
            assertEquals("<r 8>", bean.awgI2)
            assertEquals("<t>", bean.awgI5)
            assertTrue(bean.awgRandomTrailers)
            assertTrue(bean.awgDisableCookies)
            assertFalse(out.previewText().contains(account.privateKey))
            assertEquals(rendered.output.text, generator.render(account, seed, rendered.editorSettings).text)
        }
    }

    @Test fun standaloneProbePreservesNativeExportAndUsesOnlyWarp() {
        val validAccount = WarpAccount(
            java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 }),
            java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 2 }),
            "192.0.2.2", "2001:db8::2")
        for (profile in com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg.Profile.entries) {
            val out = generator.render(validAccount, seed, settings.copy(
                nativeProfile = profile, domain = "example.com",
                i = listOf("", "<r 8>", "", "", "<t>")))
            val root = JSONObject(com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity.standaloneWarpConfig(out))
            assertEquals("proxy", root.getJSONObject("route").getString("final"))
            assertFalse(root.has("outbounds"))
            val endpoints = root.getJSONArray("endpoints")
            assertEquals(1, endpoints.length())
            val endpoint = endpoints.getJSONObject(0)
            assertEquals("proxy", endpoint.getString("tag"))
            assertFalse(endpoint.has("detour"))
            assertEquals(1400, endpoint.getInt("mtu"))
            val peer = endpoint.getJSONArray("peers").getJSONObject(0)
            assertEquals("2001:db8::1", peer.getString("address"))
            assertEquals(443, peer.getInt("port"))
            assertEquals(25, peer.getInt("persistent_keepalive_interval"))
            val awg = endpoint.getJSONObject("amnezia")
            assertEquals(profile.protocol, awg.getString("ip"))
            assertEquals(profile.browser, awg.optString("ib"))
            assertEquals(if (profile.protocol == "stun") "" else "example.com", awg.optString("id"))
            assertFalse(awg.has("i1"))
            assertEquals("<r 8>", awg.getString("i2"))
            assertEquals("<t>", awg.getString("i5"))
            assertTrue(awg.getBoolean("random_trailers"))
            assertTrue(awg.getBoolean("disable_cookies"))
            val dns = root.getJSONObject("dns")
            val servers = dns.getJSONArray("servers")
            assertEquals("8.8.8.8", servers.getJSONObject(0).getString("server"))
            for (index in 0 until servers.length()) assertEquals("proxy", servers.getJSONObject(index).getString("detour"))
        }
    }

    @Test fun standaloneProbeRejectsUnsupportedSingleStackAndNonNumericPeer() {
        val validAccount = WarpAccount(
            java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 }),
            java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 2 }),
            "192.0.2.2", "2001:db8::2")
        val native = settings.copy(nativeProfile = com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg.Profile.DNS,
            domain = "example.com", customEndpoint = "192.0.2.1:2408")
        for (invalid in listOf(native.copy(ipv6 = false), native.copy(customEndpoint = "example.com:2408"))) {
            val out = generator.render(validAccount, seed, invalid)
            assertTrue(runCatching {
                com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity.standaloneWarpConfig(out)
            }.isFailure)
        }
    }

    @Test fun adaptivePreparationExportsTheExactVerifiedCandidate() = kotlinx.coroutines.runBlocking {
        val validAccount = WarpAccount(
            java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 }),
            java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 2 }),
            "192.0.2.2", "2001:db8::2")
        val tested = mutableListOf<String>()
        val attempts = mutableListOf<Pair<Int, Int>>()
        val selection = WarpAdaptivePreparation.select(generator, validAccount, seed,
            WarpGenerator.Settings(), com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection.Mode.FIRST_VERIFIED,
            onAttempt = { index, total -> attempts += index to total },
            probe = { config -> tested += config; if (tested.size == 1) -1 else 123 })
        assertEquals(2, selection.attempts)
        assertEquals(123, selection.latencyMs)
        assertEquals(listOf(1 to 16, 2 to 16), attempts)
        assertEquals(tested.last(),
            com.niefigger.hub.config.wireguard.proton.ProtonNativeConnectivity.standaloneWarpConfig(selection.prepared.output))
        assertEquals(selection.candidate.endpoint, selection.prepared.editorSettings.customEndpoint)
        assertEquals(selection.candidate.nativeProfile, selection.prepared.editorSettings.nativeProfile)
    }

    @Test fun adaptivePreparationDoesNotOverwriteManualSettings() {
        val base = WarpGenerator.Settings()
        WarpAdaptivePreparation.validate(base)
        for (invalid in listOf(base.copy(ipv6 = false),
            base.copy(endpointMode = WarpPresets.EndpointMode.CUSTOM),
            base.copy(domain = "example.com"),
            base.copy(i = listOf("<r 8>", "", "", "", "")),
            base.copy(format = WarpGenerator.Format.XRAY),
            base.copy(awg31Enabled = true))) {
            assertTrue(runCatching { WarpAdaptivePreparation.validate(invalid) }.isFailure)
        }
    }

    @Test fun standaloneSelectionReverifiesPreferenceAndRanksLatency() = kotlinx.coroutines.runBlocking {
        val policy = com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection
        val choices = policy.integratedCandidates
        val preferred = choices.last()
        val visited = mutableListOf<com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection.Candidate>()
        val cached = policy.selectStandalone(choices, com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection.Mode.ADAPTIVE,
            preferred, prepare = { it }, verify = { visited += it; 100 })
        assertEquals(listOf(preferred), visited)
        assertTrue(cached.reused)
        visited.clear()
        val ranked = policy.selectStandalone(choices, com.niefigger.hub.config.wireguard.proton.ProtonAwgSelection.Mode.LOWEST_LATENCY,
            preferred, prepare = { it }, verify = { visited += it; if (it == choices.first()) 1 else 100 })
        assertEquals(choices.size, ranked.attempts)
        assertEquals(choices.first(), ranked.candidate)
        assertEquals(1, ranked.latencyMs)
        assertEquals(choices.size, visited.size)
    }

    @Test fun nativeAwgRejectsConflictsAndOtherFormatsBeforeRegistration() {
        val profile = com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg.Profile.CHROME
        val native = settings.copy(nativeProfile = profile, domain = "example.com")
        for (invalid in listOf(native.copy(i = listOf("<r 8>", "", "", "", "")),
            native.copy(domain = "bad domain"), native.copy(format = WarpGenerator.Format.WIRESOCK),
            native.copy(format = WarpGenerator.Format.XRAY), native.copy(format = WarpGenerator.Format.CLASH))) {
            assertTrue(runCatching { generator.validate(invalid) }.isFailure)
        }
        val rendered = generator.renderForEdit(account, seed, native.copy(domain = ""))
        assertEquals(seed.domain, rendered.editorSettings.domain)
        assertTrue(rendered.output.text.contains("Id = ${seed.domain}"))
    }

    @Test fun wiresockDoesNotInheritHiddenAwg3Settings() {
        val out = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.WIRESOCK,
            domain = "example.com", wireSockIp = "DNS", wireSockIb = "Firefox"))
        assertTrue(out.fileName.endsWith(".conf"))
        for (line in listOf("Address = 192.0.2.2/32, 2001:db8::2/128",
            "Endpoint = [2001:db8::1]:443", "Id = example.com", "Ip = DNS", "Ib = Firefox",
            "PersistentKeepalive = 25")) {
            assertTrue("Missing: $line", out.text.contains(line))
        }
        for (line in listOf("RandomTrailers", "DisableCookies", "ContentPaddingAddition", "I1 =")) {
            assertFalse("Unexpected: $line", out.text.contains(line))
        }
    }

    @Test fun clashUsesSelectedEndpointAndBothIpFamilies() {
        val output = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.CLASH))
        val yaml = output.text
        assertTrue(output.fileName.endsWith(".yaml"))
        assertEquals(3, yaml.lineSequence().count { it.trim() == "server: \"2001:db8::1\"" })
        assertEquals(3, yaml.lineSequence().count { it.trim() == "port: 443" })
        assertTrue(yaml.contains("ip: \"192.0.2.2\""))
        assertTrue(yaml.contains("ipv6: \"2001:db8::2\""))
        assertTrue(yaml.contains("allowed-ips: [\"0.0.0.0/0\", \"::/0\"]"))
        assertTrue(yaml.contains("persistent-keepalive: 25"))
        assertTrue(yaml.contains("content-padding-addition: 27-97"))
        assertTrue(yaml.contains("random-trailers: true"))
        assertTrue(yaml.contains("disable-cookies: true"))
        assertTrue(yaml.contains("8.8.8.8"))
        val singleStack = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.CLASH,
            ipv6 = false, endpointMode = WarpPresets.EndpointMode.ENGAGE)).text
        assertFalse(singleStack.contains("ipv6:"))
        assertFalse(singleStack.contains("::/0"))
        assertFalse(singleStack.contains("2001:4860:4860::8888"))
        assertTrue(singleStack.contains("server: \"engage.cloudflareclient.com\""))
        assertTrue(singleStack.contains("port: 2408"))
    }

    @Test fun xrayUsesSelectedDnsAndRoutesDnsThroughWarp() {
        val out = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.XRAY,
            ipv6 = false, customEndpoint = "192.0.2.1:2408", domain = "example.com"))
        val json = JSONObject(out.text)
        val outbound = json.getJSONArray("outbounds").getJSONObject(0)
        val wg = outbound.getJSONObject("settings")
        val peer = wg.getJSONArray("peers").getJSONObject(0)
        assertEquals("test-private", wg.getString("secretKey"))
        assertEquals("test-public", peer.getString("publicKey"))
        assertEquals("192.0.2.1:2408", peer.getString("endpoint"))
        assertEquals(1400, wg.getInt("mtu"))
        assertEquals(25, peer.getInt("keepAlive"))
        assertEquals("192.0.2.2/32", wg.getJSONArray("address").getString(0))
        assertEquals(1, wg.getJSONArray("address").length())
        assertEquals(1, peer.getJSONArray("allowedIPs").length())
        assertEquals("0.0.0.0/0", peer.getJSONArray("allowedIPs").getString(0))
        assertEquals(listOf("8.8.8.8", "8.8.4.4"), wg.getJSONArray("remoteDNS").let { a ->
            List(a.length()) { a.getString(it) }
        })
        assertEquals(wg.getJSONArray("remoteDNS").toString(),
            json.getJSONObject("dns").getJSONArray("servers").toString())
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        assertEquals(1, rules.length())
        assertEquals("warp", rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("noise-out", outbound.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        val noises = json.getJSONArray("outbounds").getJSONObject(1).getJSONObject("settings").getJSONArray("noises")
        assertEquals(1, noises.length())
        assertEquals("hex", noises.getJSONObject(0).getString("type"))
        assertFalse(out.text.contains("RandomTrailers"))
    }

    @Test fun disabledAdvancedSettingsDoNotLeakIntoAwgOrClash() {
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.CLASH)) {
            val output = generator.render(account, seed, settings.copy(format = format,
                awg3Enabled = false, awg31Enabled = false)).text
            for (field in listOf("ContentPaddingAddition", "content-padding-addition", "RandomTrailers",
                "random-trailers", "DisableCookies", "disable-cookies")) assertFalse(output.contains(field))
        }
    }
    @Test fun noJunkOmitsAllJunkFieldsAndKeepsSignatures() {
        val keys = setOf("jc", "jmin", "jmax")
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.WIRESOCK, WarpGenerator.Format.CLASH)) {
            val disabled = generator.render(account, seed, settings.copy(format = format, noJunk = true)).text
            val enabled = generator.render(account, seed, settings.copy(format = format, noJunk = false)).text
            fun fields(text: String) = text.lineSequence().map {
                it.trim().substringBefore('=').substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            }.filter { it in keys }.toSet()
            assertTrue(fields(disabled).isEmpty())
            assertEquals(keys, fields(enabled))
            assertTrue(disabled.contains(when (format) {
                WarpGenerator.Format.AWG -> "I1 = "
                WarpGenerator.Format.WIRESOCK -> "Id = "
                else -> "i1:"
            }))
        }
    }
    @Test fun junkFieldsPrecedePaddingAndHeadersInConfFormats() {
        val expected = listOf("Jc = 4", "Jmin = 40", "Jmax = 70",
            "S1 = 0", "S2 = 0", "S3 = 0", "S4 = 0",
            "H1 = 1", "H2 = 2", "H3 = 3", "H4 = 4")
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.WIRESOCK)) {
            val output = generator.render(account, seed, settings.copy(format = format, noJunk = false)).text
            val fields = output.lineSequence().filter { it in expected }.toList()
            assertEquals(expected, fields)
        }
    }

    @Test fun customObfuscationReachesConfAndClash() {
        val custom = settings.copy(noJunk = false,
            junkOverrides = mapOf("jc" to "9", "jmin" to "30", "jmax" to "80"),
            paddingHeaders = mapOf("s1" to "12", "s4" to "15", "h1" to "100-199", "h4" to "400"),
            i = listOf("<b 0xaabb>", "<r 10>", "<t>", "<rd 4>", "<rc 2>"))
        val conf = generator.render(account, seed, custom).text
        for (line in listOf("Jc = 9", "Jmin = 30", "Jmax = 80", "S1 = 12", "S4 = 15",
            "H1 = 100-199", "H4 = 400", "I1 = <b 0xaabb>", "I2 = <r 10>", "I3 = <t>",
            "I4 = <rd 4>", "I5 = <rc 2>")) assertTrue(line, conf.lineSequence().any { it == line })
        val yaml = generator.render(account, seed, custom.copy(format = WarpGenerator.Format.CLASH)).text
        for (line in listOf("jc: 9", "s1: 12", "h1: \"100-199\"", "i5: \"<rc 2>\"")) {
            assertEquals(line, 3, yaml.lineSequence().count { it.trim() == line })
        }
        val wireSock = generator.render(account, seed, custom.copy(format = WarpGenerator.Format.WIRESOCK)).text
        assertTrue(wireSock.contains("H1 = 100-199"))
        assertFalse(wireSock.contains("I1 ="))
    }

    @Test fun customXrayJunkAndStaticI1AreExported() {
        val output = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.XRAY,
            noJunk = false, junkOverrides = mapOf("jc" to "2", "jmin" to "11", "jmax" to "22"),
            i = listOf("<b 0xaabb><b 0xccdd>", "", "", "", "")))
        val noises = JSONObject(output.text).getJSONArray("outbounds").getJSONObject(1)
            .getJSONObject("settings").getJSONArray("noises")
        assertEquals(3, noises.length())
        assertEquals("aabbccdd", noises.getJSONObject(0).getString("packet"))
        assertEquals("11-22", noises.getJSONObject(1).getString("packet"))
    }

    @Test fun invalidCustomOptionsFailBeforeRegistration() {
        val invalid = listOf(settings.copy(noJunk = false, junkOverrides = mapOf("jc" to "129")),
            settings.copy(noJunk = false, junkOverrides = mapOf("jmin" to "90", "jmax" to "80")),
            settings.copy(noJunk = false, paddingHeaders = mapOf("h1" to "1-2")),
            settings.copy(i = listOf("<b 0xa>", "", "", "", "")),
            settings.copy(format = WarpGenerator.Format.XRAY, i = listOf("<r 5>", "", "", "", "")))
        for (s in invalid) {
            try { generator.validate(s); fail("Invalid custom settings accepted") }
            catch (_: IllegalArgumentException) { }
        }
        val ignored = settings.copy(noJunk = true, junkOverrides = mapOf("jc" to "invalid"),
            paddingHeaders = mapOf("h1" to "invalid"))
        generator.validate(ignored)
        assertFalse(generator.render(account, seed, ignored).text.contains("Jc ="))
    }

    @Test fun awg1ModeOmitsJunkPaddingAndHeadersWithoutLosingSignatures() {
        val selected = settings.copy(junkOverrides = mapOf("jc" to "9"),
            paddingHeaders = mapOf("s1" to "12", "h1" to "100-199"),
            i = listOf("<b 0xaabb>", "", "", "", "<t>"))
        val keys = setOf("jc", "jmin", "jmax") + (1..4).map { "s$it" } + (1..4).map { "h$it" }
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.CLASH, WarpGenerator.Format.WIRESOCK)) {
            fun render(awg1: Boolean) = generator.render(account, seed, selected.copy(format = format, noJunk = awg1)).text
            fun fields(text: String) = text.lineSequence().map {
                it.trim().substringBefore('=').substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            }.filter { it in keys }.toSet()
            val legacy = render(true)
            assertTrue(fields(legacy).isEmpty())
            assertEquals(keys, fields(render(false)))
            if (format != WarpGenerator.Format.WIRESOCK) assertTrue(legacy.contains("<b 0xaabb>"))
        }
    }
}
