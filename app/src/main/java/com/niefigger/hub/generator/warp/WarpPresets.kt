package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.WarpConfExporter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

internal class WarpPresets(readAsset: (String) -> String) {
    private val data by lazy { JSONObject(readAsset("generator/warp_data.json")) }
    data class Dns(val id: String, val label: String, val addresses: List<String>)
    data class Seed(val port: Int, val prefix: String, val last: Int, val number: Int, val domain: String, val xray: String)
    enum class EndpointMode { RANDOM, ENGAGE, CUSTOM }
    val dns = listOf(
        Dns("cf", "Cloudflare 1.1.1.1", "1.1.1.1, 1.0.0.1, 2606:4700:4700::1111, 2606:4700:4700::1001".split(", ")),
        Dns("google", "Google 8.8.8.8", "8.8.8.8, 8.8.4.4, 2001:4860:4860::8888, 2001:4860:4860::8844".split(", ")),
        Dns("malw", "dns.malw.link", "95.216.204.218, 80.253.249.40, 2a01:4f9:c014:6dac::1, 2a12:bec4:1460:5b7::2".split(", ")),
        Dns("xbox", "xbox-dns.ru", "111.88.96.54, 111.88.96.55, 2a00:ab00:1233:26::50, 2a00:ab00:1233:26::51".split(", ")),
        Dns("geohide", "geohide.ru", "45.155.204.190, 37.230.192.51, 159.194.200.33, 193.233.112.67, 193.233.112.88".split(", ")),
        Dns("comss", "dns.comss.one", "83.220.169.155, 212.109.195.93, 195.133.25.16, 2a01:230:4:915::2, 2a01:230:4:306::2".split(", "))
    )
    private val prefixes = listOf("162.159.192.", "162.159.195.", "engage.cloudflareclient.com", "8.6.112.", "8.34.70.", "8.34.146.", "8.35.211.", "8.39.125.", "8.39.204.", "8.39.214.", "8.47.69.", "188.114.96.", "188.114.97.", "188.114.98.", "188.114.99.")
    private val labels = mapOf("youtube" to "YouTube", "discord" to "Discord", "whatsapp" to "WhatsApp", "telegram" to "Telegram", "twitter" to "Twitter", "instagram" to "Instagram", "facebook" to "Facebook", "viber" to "Viber", "itch" to "Itch.io", "rutracker" to "RuTracker", "rutor" to "Rutor", "nnmclub" to "NNMClub", "bestchange" to "BestChange", "animego" to "AnimeGo", "hdrezka" to "HDrezka")
    private val sites by lazy { data.getJSONObject("sites") }
    val siteNames by lazy { sites.keys().asSequence().associateWith { labels[it] ?: it } }
    private fun strings(a: JSONArray) = List(a.length()) { a.getString(it) }
    val clash by lazy { data.getJSONArray("clash").let { a -> List(a.length()) { strings(a.getJSONArray(it)) } } }
    private fun randomString(a: JSONArray, random: Random): String = a.getString(random.nextInt(a.length()))
    private fun parsePackets(name: String): Map<String, String> =
        // The bundled SIP preset stores a literal backslash-n between I1 and I2.
        // Decode only this asset, never signatures entered by the user.
        data.getJSONObject("awgVariants").getString(name).replace("\\n", "\n")
            .lineSequence().filter { it.isNotBlank() }
            .fold(linkedMapOf<String, String>()) { result, line ->
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=', "").trim()
                require(key in setOf("I1", "I2") && value.isNotBlank() && key !in result)
                result[key] = value
                result
            }.also { require("I1" in it) }

    private val quicPackets by lazy { parsePackets("quic") }
    private val sipPackets by lazy { parsePackets("sip") }

    fun awgPackets(variant: WarpConfExporter.Variant): Map<String, String> {
        require(variant != WarpConfExporter.Variant.DOMAIN)
        return if (variant == WarpConfExporter.Variant.QUIC) quicPackets else sipPackets
    }
    fun nativeAwgDomains(): List<String> = strings(data.getJSONArray("domains"))

    fun newSeed(random: Random = Random.Default): Seed {
        val ports = data.getJSONArray("ports")
        return Seed(ports.getInt(random.nextInt(ports.length())), prefixes.random(random),
            random.nextInt(1, 11), random.nextInt(10, 100),
            randomString(data.getJSONArray("domains"), random), randomString(data.getJSONArray("xray"), random))
    }
    fun endpoint(mode: EndpointMode, seed: Seed, custom: String = "") = when (mode) {
        EndpointMode.ENGAGE -> "engage.cloudflareclient.com:2408"
        EndpointMode.CUSTOM -> custom.trim().ifEmpty { "162.159.192.1:2408" }
        EndpointMode.RANDOM -> if (seed.prefix == "engage.cloudflareclient.com") "${seed.prefix}:${seed.port}" else "${seed.prefix}${seed.last}:${seed.port}"
    }
    private fun parseRoutes(raw: String): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private val fullV4 = listOf("0.0.0.0/0")
    private val fullDual = listOf("0.0.0.0/0", "::/0")
    private val noLanDual by lazy { parseRoutes(data.getString("nolan")) }
    private val noLanV4 by lazy { noLanDual.filterNot { ':' in it } }
    private val serviceRoutes by lazy {
        siteNames.keys.associateWith { id -> lazy { parseRoutes(sites.getString(id)) } }
    }

    fun allowedIps(ipv6: Boolean, excludeLan: Boolean, selected: Set<String>): List<String> {
        if (excludeLan) return if (ipv6) noLanDual else noLanV4
        if (selected.isEmpty()) return if (ipv6) fullDual else fullV4
        // Keep catalog order, remove duplicates across selected services.
        return buildList {
            val seen = mutableSetOf<String>()
            for ((id, routes) in serviceRoutes) {
                if (id !in selected) continue
                for (route in routes.value) {
                    if ((ipv6 || ':' !in route) && seen.add(route)) add(route)
                }
            }
        }
    }
}
