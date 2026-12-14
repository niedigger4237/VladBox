package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.v2ray.XrayBalancerPlan
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.SubscriptionFailure
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** One attempt. No raw strings from the response or request are retained. */
internal class SubscriptionAudit(private val sourceId: Long, preference: Int?, private val local: Boolean) {
    private val configured = if (preference == SubscriptionBean.FORMAT_XRAY_JSON) "XRAY_JSON" else "AUTO"
    private var media = "absent"
    private var bytes = 0
    private var format = "unknown"
    private var layers = 0
    private var documents = 0
    private var definitions = 0
    private var checked = 0
    private var rejected: Int? = null
    fun reviewed(report: com.niefigger.hub.subscription.parse.ProviderReview) {
        checked = report.compatible
        rejected = report.incompatible
        reason = report.blocked?.name ?: report.rows.mapNotNull { it.reason?.name }.distinct()
            .joinToString(",").ifEmpty { "NONE" }
    }

    fun validated() { checked++ }
    private var topology = SubscriptionTopology(0, 0, 0, 0)
    private var result = "REJECTED"
    private var reason = "NONE"

    fun response(body: String, type: String) {
        bytes = body.toByteArray().size
        media = SubscriptionDiagnostics.mediaType(type)
    }

    fun envelope(input: SubscriptionEnvelope) {
        layers = input.layers
        val text = input.text
        format = when {
            text.startsWith("<") -> "markup"
            text.startsWith("[Interface]", true) -> "wireguard"
            text.startsWith("{") || text.startsWith("[") -> "json"
            text.contains("proxies:") -> "clash-yaml"
            text.contains("://") -> "links"
            else -> "unknown"
        }
        if (format != "unknown" && format != "markup") documents = 1
    }

    fun structured(root: Any) {
        documents = 0
        var xray = 0
        fun visit(node: Any) {
            when (node) {
                is JSONArray -> for (i in 0 until node.length()) visit(node.get(i))
                is JSONObject -> {
                    documents++
                    if (XrayBalancerPlan.hasDefinitions(node) || XrayJsonImport.recognizes(node)) xray++
                    definitions += node.optJSONObject("routing")?.optJSONArray("balancers")?.length() ?: 0
                    if (node.optJSONArray("servers") != null && node.optInt("version") == 1) format = "sip008-like"
                }
            }
        }
        visit(root)
        if (xray > 0) format = if (xray == documents) "xray-json" else "mixed-json"
    }

    fun accepted(profiles: List<AbstractBean>) {
        topology = SubscriptionTopology.count(profiles)
        result = "PARSED"
        if (definitions == 0) reason = "NO_STRUCTURED_DEFINITIONS"
    }

    fun failed(error: Exception) {
        if (reason != "NONE") return
        reason = when (error) {
            is CancellationException -> "CANCELLED"
            is SubscriptionFailure -> when (error.kind) {
                SubscriptionError.RESPONSE_TOO_LARGE -> "LIMIT_EXCEEDED"
                SubscriptionError.XRAY_JSON_REQUIRED -> "FORMAT_MISMATCH"
                SubscriptionError.INVALID_CONFIG -> "INVALID_DEFINITION"
                else -> error.kind.name
            }
            else -> AutoSelectValidator.problem(error).name
        }
    }

    fun summary(): String {
        val requested = if (local) "LOCAL" else "UNCHANGED"
        // Admission stops at the first error. The other definitions have unknown compatibility.
        val unsupported = rejected ?: if (definitions > 0 && (reason.startsWith("UNSUPPORTED_") || reason.startsWith("XHTTP_") ||
            reason == "INCOMPLETE_MONITOR_COVERAGE" || reason == "INVALID_MEMBER_REFERENCE")) 1 else 0
        val validated = maxOf(checked, topology.groups)
        val unchecked = (definitions - validated - unsupported).coerceAtLeast(0)
        return "Subscription acquisition sourceId=$sourceId configuredFormat=$configured requestedFormat=$requested" +
            " detectedFormat=$format responseContentType=$media responseBytes=$bytes encodingLayers=$layers" +
            " documentCount=$documents physicalProfiles=${topology.ordinary + topology.local}" +
            " detectedBalancerDefinitions=$definitions acceptedBalancerDefinitions=${topology.groups}" +
            " unsupportedBalancerDefinitions=$unsupported loopbackProfiles=${topology.local}" +
            " validatedDefinitions=$validated uncheckedDefinitions=$unchecked" +
            " unsupportedCapabilities=$reason result=$result"
    }
}
