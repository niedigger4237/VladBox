package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.v2ray.XrayBalancerPlan
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.util.encoding.Base64Codec
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI

/**
 * Format expectation, not provider detection or access negotiation.
 * Use the URL supplied by the user verbatim. Never probe alternative URLs,
 * change identity, infer a provider from a hostname or trust Content-Type.
 */
internal object SubscriptionFormatNegotiation {
    enum class Expectation { AUTO, XRAY_JSON }

    // Explicit preference works with any source, including local files. The
    // /json suffix alone remains ambiguous across providers.
    fun expectation(link: String, preference: Int? = SubscriptionBean.FORMAT_AUTO): Expectation {
        when (preference) {
            SubscriptionBean.FORMAT_XRAY_JSON -> return Expectation.XRAY_JSON
            null, SubscriptionBean.FORMAT_AUTO -> Unit
            else -> error("Invalid subscription response format")
        }
        if (SubscriptionRequestOptions.origin(link) == null) return Expectation.AUTO
        val path = runCatching { URI(link).rawPath }.getOrNull().orEmpty()
        return if (path.trimEnd('/').substringAfterLast('/') == "v2ray-json")
            Expectation.XRAY_JSON else Expectation.AUTO
    }

    // The shared strict envelope validator bounds decoded JSON to 8 MiB.
    // Account for Base64 expansion and a reasonable amount of wrapping.
    private const val MAX_ENCODED_CHARS = AutoSelectBean.MAX_DEFINITION_LENGTH * 3

    /**
     * Return a validated Xray JSON document for the existing import parser.
     * null means the requested format was not returned. Malformed or oversized
     * structured content is an error, not a reason to fall back to flat links.
     */
    fun xrayDocument(body: String): String? {
        require(body.length <= MAX_ENCODED_CHARS) { "Subscription response exceeds format limit" }
        fun normalized(s: String) = s.trim().removePrefix("\uFEFF").trim()
        var source = normalized(body)
        if (!source.startsWith("{") && !source.startsWith("[")) {
            val compact = source.filterNot { it.isWhitespace() }
            if (compact.isEmpty()) return null
            val decoded = runCatching { Base64Codec.decode(compact) }
                .recoverCatching { Base64Codec.decodeUrl(compact) }.getOrNull() ?: return null
            source = normalized(decoded.toString(Charsets.UTF_8))
            if (!source.startsWith("{") && !source.startsWith("[")) return null
        }
        AutoSelectValidator.checkJson(source, envelope = true)
        val reader = JSONTokener(source)
        val root = reader.nextValue()
        require(reader.nextClean() == '\u0000') { "Unexpected content after Xray JSON" }
        // Unlike recognizes(array), every independent document must be Xray.
        // A non-Xray entry must not silently disappear from a strict response.
        fun isXray(value: Any?): Boolean = when (value) {
            is JSONObject -> XrayBalancerPlan.hasDefinitions(value) || XrayJsonImport.recognizes(value)
            is JSONArray -> value.length() > 0 && (0 until value.length()).all { isXray(value.opt(it)) }
            else -> false
        }
        return source.takeIf { isXray(root) }
    }
}
