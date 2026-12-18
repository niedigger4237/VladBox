package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation
import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.config.wireguard.proton.ProtonNativeAwg
import com.niefigger.hub.config.wireguard.WarpStructuredExporter
import com.niefigger.hub.protocol.quic.QuicI1Generator
import com.niefigger.hub.config.wireguard.validation.ProtonAwgValidation

/** Stateless configuration rendering; account and seed are owned by the caller. */
internal class WarpGenerator(readAsset: (String) -> String) {
    val presets = WarpPresets(readAsset)
    enum class Format { AWG, WIRESOCK, CLASH, XRAY }
    data class Settings(
        val format: Format = Format.AWG,
        val variant: WarpConfExporter.Variant = WarpConfExporter.Variant.QUIC,
        val endpointMode: WarpPresets.EndpointMode = WarpPresets.EndpointMode.RANDOM,
        val customEndpoint: String = "",
        val domain: String = "",
        val dnsId: String = "cf",
        val ipv6: Boolean = true,
        val mtu: Int = 1280,
        val keepalive: Int? = null,
        val noJunk: Boolean = false,
        val excludeLan: Boolean = false,
        val sites: Set<String> = emptySet(),
        val awg3Enabled: Boolean = false,
        val awg31Enabled: Boolean = false,
        val awg3: Map<String, String> = mapOf("ContentPaddingAddition" to "27-97", "MaxHandshakeAttempts" to "18-26", "KeepaliveTimeout" to "9-16", "RejectAfterTime" to "171-196", "RekeyAfterTime" to "116-131", "RekeyTimeout" to "6-9"),
        val randomTrailers: Boolean = false,
        val disableCookies: Boolean = true,
        val wireSockIp: String = "QUIC",
        val wireSockIb: String = "Chrome",
        val junkOverrides: Map<String, String> = emptyMap(),
        val paddingHeaders: Map<String, String> = emptyMap(),
        val i: List<String> = List(5) { "" },
        val nativeProfile: ProtonNativeAwg.Profile? = null
    )

    fun validate(s: Settings) {
        WarpConfigValidation.network(s.mtu, s.keepalive, s.ipv6)
        if (!s.noJunk) WarpConfigValidation.junk(s.junkOverrides, s.format == Format.XRAY, s.format == Format.WIRESOCK)
        if (!s.noJunk && s.format != Format.XRAY) ProtonAwgValidation.paddingHeaders(s.paddingHeaders)
        if (s.format != Format.WIRESOCK) WarpConfigValidation.signatures(s.i, s.format == Format.XRAY)
        val native = s.nativeProfile
        if (native != null) {
            require(s.format == Format.AWG) { "Native I1 requires AmneziaWG format" }
            require(s.i.first().isBlank()) { "Native I1 conflicts with manual I1" }
            if (native != ProtonNativeAwg.Profile.STUN && s.domain.isNotBlank()) {
                require(ProtonNativeAwg.validDomain(WarpConfigValidation.domain(s.domain))) { "Invalid native AWG domain" }
            }
        }
        require(presets.dns.any { it.id == s.dnsId }) { "Unknown DNS preset" }
        if (s.endpointMode == WarpPresets.EndpointMode.CUSTOM && s.customEndpoint.isNotBlank()) {
            WarpConfigValidation.endpoint(s.customEndpoint)
        }
        if (s.format == Format.WIRESOCK || s.format == Format.XRAY ||
            (s.format == Format.AWG && s.variant == WarpConfExporter.Variant.DOMAIN)) {
            if (s.domain.isNotBlank()) WarpConfigValidation.domain(s.domain)
        }
        if (s.format == Format.WIRESOCK) {
            require(s.wireSockIp in listOf("QUIC", "DNS") && s.wireSockIb in listOf("Chrome", "Firefox", "cURL")) {
                "Invalid WireSock masking options"
            }
        }
        if (s.format == Format.AWG || s.format == Format.WIRESOCK) {
            require(s.sites.all { it in presets.siteNames }) { "Unknown split tunneling service" }
            require(presets.allowedIps(s.ipv6, s.excludeLan, s.sites).isNotEmpty()) { "No allowed IP addresses for the selected services" }
        }
        if (s.awg3Enabled && (s.format == Format.AWG || s.format == Format.CLASH)) {
            WarpConfigValidation.ranges(s.awg3)
        }
    }

    class Rendered(val output: WarpConfExporter.Output, val editorSettings: Settings)

    fun render(account: WarpAccount, seed: WarpPresets.Seed,
               settings: Settings): WarpConfExporter.Output = renderForEdit(account, seed, settings).output

    fun renderForEdit(account: WarpAccount, seed: WarpPresets.Seed,
                      settings: Settings): Rendered {
        val s = settings
        validate(s)
        val native = s.nativeProfile
        val domain = if (native == ProtonNativeAwg.Profile.STUN) "" else if (native != null || s.format == Format.WIRESOCK || s.format == Format.XRAY ||
            (s.format == Format.AWG && s.variant == WarpConfExporter.Variant.DOMAIN))
            WarpConfigValidation.domain(s.domain.trim().ifEmpty { seed.domain })
        else seed.domain
        val awg31 = s.awg31Enabled && (s.format == Format.AWG || s.format == Format.CLASH)
        val options = WarpConfExporter.Options(
            endpoint = WarpConfigValidation.endpoint(presets.endpoint(s.endpointMode, seed, s.customEndpoint)),
            dns = presets.dns.first { it.id == s.dnsId }.addresses,
            // Structured clients perform their own routing; hidden split settings
            // must not carry over from the .conf formats.
            allowedIps = if (s.format == Format.AWG || s.format == Format.WIRESOCK)
                presets.allowedIps(s.ipv6, s.excludeLan, s.sites)
            else presets.allowedIps(s.ipv6, false, emptySet()),
            ipv6 = s.ipv6, mtu = s.mtu, keepalive = s.keepalive,
            noJunk = s.noJunk, awg3 = if (s.awg3Enabled && (s.format == Format.AWG || s.format == Format.CLASH)) WarpConfigValidation.ranges(s.awg3) else emptyMap(),
            randomTrailers = awg31 && s.randomTrailers, disableCookies = awg31 && s.disableCookies,
            junkOverrides = s.junkOverrides, paddingHeaders = s.paddingHeaders, i = s.i
        )
        var applied = s.copy(endpointMode = WarpPresets.EndpointMode.CUSTOM,
            customEndpoint = options.endpoint,
            // Bundled Xray packets do not carry a known source domain in the seed.
            // Do not display an unrelated randomly selected domain for them.
            domain = if (native != null || s.format == Format.WIRESOCK ||
                (s.format == Format.XRAY && s.domain.isNotBlank()) ||
                (s.format == Format.AWG && s.variant == WarpConfExporter.Variant.DOMAIN)) domain else s.domain,
            junkOverrides = if (s.noJunk) s.junkOverrides else WarpConfigValidation.junk(s.junkOverrides,
                xray = s.format == Format.XRAY, wireSock = s.format == Format.WIRESOCK),
            paddingHeaders = if (!s.noJunk && (s.format == Format.AWG || s.format == Format.WIRESOCK ||
                (s.format == Format.CLASH && s.paddingHeaders.values.any { it.isNotBlank() })))
                ProtonAwgValidation.paddingHeaders(s.paddingHeaders) else s.paddingHeaders)
        val output = when (s.format) {
            Format.AWG -> if (native != null) {
                applied = applied.copy(i = WarpConfigValidation.signatures(s.i))
                WarpConfExporter.nativeAwg(account, options, native, seed.number, domain)
            } else {
                val packets = if (s.variant == WarpConfExporter.Variant.DOMAIN)
                    mapOf("I1" to QuicI1Generator.generate(domain))
                else presets.awgPackets(s.variant)
                applied = applied.copy(i = WarpConfigValidation.signatures(s.i).mapIndexed { n, value ->
                    value.ifBlank { packets["I${n + 1}"].orEmpty() }
                })
                WarpConfExporter.awg(account, options, s.variant, seed.number,
                    packets.getValue("I1"), packets["I2"])
            }
            Format.WIRESOCK -> WarpConfExporter.wireSock(account, options, seed.number,
                domain, s.wireSockIp, s.wireSockIb)
            Format.CLASH -> WarpStructuredExporter.clash(account, options, seed.number, presets.clash)
            Format.XRAY -> {
                val hex = WarpConfigValidation.signatures(s.i, xray = true).first().ifBlank {
                    if (s.domain.isBlank()) seed.xray
                    else QuicI1Generator.generate(domain).removePrefix("<b 0x").removeSuffix(">")
                }
                applied = applied.copy(i = listOf("<b 0x$hex>") + s.i.drop(1))
                WarpStructuredExporter.xray(account, options, seed.number, hex)
            }
        }
        return Rendered(output, applied)
    }
}
