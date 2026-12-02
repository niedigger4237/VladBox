package io.nekohasekai.sagernet.fmt

import java.net.URI

/** An installed asset is updated only from its recorded exact source.
 * Provider selection is a separate explicit download operation. */
internal object SrsSourcePolicy {
    private const val official = "https://raw.githubusercontent.com/SagerNet/"
    private const val runet = "https://raw.githubusercontent.com/runetfreedom/russia-v2ray-rules-dat/release/sing-box/"
    val runetNames = listOf("geoip-ru-blocked.srs", "geoip-ru-blocked-community.srs",
        "geosite-ru-blocked.srs", "geosite-ru-blocked-all.srs",
        "geosite-ru-available-only-inside.srs", "geosite-category-ru.srs")

    private fun validName(name: String): Boolean =
        name.length <= 200 && name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._!-]*\\.srs"))

    fun exact(source: String): String {
        val value = source.trim()
        val uri = runCatching { URI(value) }.getOrNull()
        require(value.length <= 16384 && uri != null && uri.scheme.equals("https", true) &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null &&
            (uri.port == -1 || uri.port in 1..65535)) { "Invalid HTTPS SRS source" }
        return value
    }

    fun resolve(source: String, name: String): String {
        require(validName(name)) { "Invalid SRS filename" }
        if ("{name}" in source) return exact(source.replace("{name}", name))
        val value = exact(source)
        val uri = URI(value)
        if (uri.path.orEmpty().endsWith(".srs", true)) return value
        require(uri.rawQuery == null) { "Use an SRS URL or {name} template for sources with a query" }
        return exact(value.trimEnd('/') + "/" + name)
    }

    fun providerUrl(provider: Int, name: String): String? {
        if (!validName(name) || name == "geosite-ru-suffixes.srs") return null
        val kind = when {
            name.startsWith("geoip-") -> "geoip"
            name.startsWith("geosite-") -> "geosite"
            else -> return null
        }
        return when (provider) {
            0 -> official + "sing-$kind/rule-set/$name"
            5 -> if (name in runetNames) runet + "rule-set-$kind/$name" else null
            else -> null
        }
    }

    const val LOCAL_LABEL = "Local (no updates)"

    fun protectedLocal(name: String): Boolean = name.equals("geosite-ru-suffixes.srs", true)

    // The APK packager can also use these RunetFreedom fallback files.
    // Expose them for explicit assignment without expanding the existing
    // provider-wide download operation.
    private val runetFallbackNames = setOf(
        "geosite-category-ads-all.srs", "geoip-ru.srs", "geoip-private.srs",
        "geosite-category-gov-ru.srs", "geosite-category-ru.srs",
        "geosite-yandex.srs", "geosite-mailru.srs", "geosite-vk.srs", "geosite-private.srs"
    )

    fun assignmentUrl(provider: Int, name: String): String? =
        if (provider == 5 && name in runetFallbackNames)
            runet + "rule-set-" + name.substringBefore('-') + "/" + name
        else providerUrl(provider, name)

    // Only catalog-shaped names are probed. Named custom slots are never
    // silently redirected to a public provider.
    fun candidates(name: String): List<String> {
        if (protectedLocal(name) || name.equals("geoip-custom.srs", true) ||
            name.equals("geosite-custom.srs", true)) return emptyList()
        return listOfNotNull(assignmentUrl(0, name), assignmentUrl(5, name)).distinct()
    }

    fun label(url: String): String = when {
        url.startsWith(official + "sing-geoip/rule-set/") ||
            url.startsWith(official + "sing-geosite/rule-set/") -> "SagerNet"
        url.startsWith(runet) -> "RunetFreedom"
        else -> "Custom"
    }

    fun mayDownload(existing: Boolean, recorded: String?, requested: String): Boolean =
        !existing || recorded?.trim() == requested
}
