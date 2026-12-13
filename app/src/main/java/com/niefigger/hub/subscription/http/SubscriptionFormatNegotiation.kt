package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.v2ray.XrayBalancerPlan
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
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

    fun xrayDocument(body: String): String? {
        val source = SubscriptionEnvelope.read(body).text
        if (!source.startsWith("{") && !source.startsWith("[")) return null
        AutoSelectValidator.checkJson(source, envelope = true)
        val reader = JSONTokener(source)
        val root = reader.nextValue()
        require(reader.nextClean() == '\u0000') { "Unexpected content after Xray JSON" }
        return source.takeIf { isXray(root) }
    }

    // Every independent document must be Xray. Never discard an unrelated document.
    fun isXray(value: Any?): Boolean = when (value) {
        is JSONObject -> XrayBalancerPlan.hasDefinitions(value) || XrayJsonImport.recognizes(value)
        is JSONArray -> value.length() > 0 && (0 until value.length()).all { isXray(value.opt(it)) }
        else -> false
    }
}
