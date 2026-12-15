package com.niefigger.hub.subscription.parse

import com.niefigger.hub.subscription.http.SubscriptionAudit
import com.niefigger.hub.subscription.http.SubscriptionEnvelope
import com.niefigger.hub.subscription.http.SubscriptionFormatNegotiation
import com.niefigger.hub.fmt.internal.DefinitionProblem
import com.niefigger.hub.fmt.internal.AutoSelectAdmission
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.fmt.v2ray.XrayBalancerPlan
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.fmt.ProfileJsonNames
import com.niefigger.hub.fmt.config.MasqueImport
import com.niefigger.hub.fmt.v2ray.parseV2Ray
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.yaml.snakeyaml.error.YAMLException
import com.niefigger.hub.fmt.importing.parseProxies
import com.niefigger.hub.util.encoding.Base64Codec
import com.niefigger.hub.util.encoding.decodeBase64UrlSafe
import com.niefigger.hub.util.logging.Logs

/** Format dispatch shared by subscription refresh and manual profile import. */
internal object SubscriptionFormatParser {
    @Suppress("UNCHECKED_CAST")
    suspend fun parseRaw(text: String, fileName: String = "", onXrayChains: ((List<XrayJsonImport.ImportedChain>) -> Unit)? = null, onXrayProfiles: (() -> Unit)? = null, allowAutoSelectDefinitions: Boolean = false,
        audit: SubscriptionAudit? = null, requireXray: Boolean = false, review: com.niefigger.hub.subscription.parse.ReviewDecision? = null): List<AbstractBean>? {

        val proxies = mutableListOf<AbstractBean>()

        val normalized = if (allowAutoSelectDefinitions) {
            val input = SubscriptionEnvelope.read(text)
            audit?.envelope(input)
            require(!input.text.startsWith("<")) { "Invalid subscription content" }
            if (requireXray && (!input.text.startsWith("{") && !input.text.startsWith("[") ||
                    input.text.startsWith("[Interface]", true))) DefinitionProblem.FORMAT_MISMATCH.reject()
            input.text
        } else text.trim().removePrefix("\uFEFF").trim()
        if (normalized.startsWith(com.niefigger.hub.fmt.PortableChainBundle.PREFIX)) {
            require(onXrayChains != null) { "SN chain bundles require managed profile import" }
            val bundle = com.niefigger.hub.fmt.PortableChainBundle.parse(normalized)
            onXrayChains(bundle.chains)
            return bundle.beans
        }
        require(!normalized.lineSequence().any { it.trim().startsWith(com.niefigger.hub.fmt.PortableChainBundle.PREFIX) }) {
            "Import SN chain bundles separately"
        }
        // Preserve errors for a single SN profile instead of falling back
        // to generic link parsing, which intentionally tolerates bad list entries.
        if (normalized.startsWith("sn://") && !normalized.startsWith("sn://subscription?") &&
            normalized.none { it.isWhitespace() }) {
            return listOf(com.niefigger.hub.fmt.parseUniversal(normalized))
        }
        // A single VLESS URI is unambiguous. Keep its parse error instead of
        // letting lenient JSONTokener interpret a URI prefix as a JSON scalar.
        if (normalized.startsWith("vless://", ignoreCase = true) &&
            !normalized.contains('\n') && !normalized.contains('\r') &&
            !Regex("\\s+[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(normalized)) {
            val bean = parseV2Ray(normalized)
            bean.initializeDefaultValues()
            return listOf(bean)
        }

        // Detect Xray before generic JSON/YAML and preserve its validation errors.
        // JSONTokener also accepts bare words; only structured JSON is a config.
        fun structuredReader(source: String): JSONTokener? {
            // WireGuard INI is not JSON. Preserve the existing non-JSON path.
            if (source.startsWith("[Interface]", ignoreCase = true)) return null
            if (!source.startsWith("{") && !source.startsWith("[")) return null
            // Explicit structured subscription input must never be recovered
            // as a list of share links after a malformed JSON envelope.
            if (allowAutoSelectDefinitions || source.contains("\"balancers\"") ||
                source.contains("\"balancerTag\"")) {
                AutoSelectValidator.checkJson(source, envelope = true)
            }
            return JSONTokener(source)
        }
        fun readCandidate(reader: JSONTokener): Any? =
            if (allowAutoSelectDefinitions) reader.nextValue()
            else runCatching { reader.nextValue() }.getOrNull()
        val jsonReader = structuredReader(normalized)
        val jsonCandidate = jsonReader?.let(::readCandidate)
        if (jsonCandidate != null) audit?.structured(jsonCandidate)
        if (requireXray && !SubscriptionFormatNegotiation.isXray(jsonCandidate))
            DefinitionProblem.FORMAT_MISMATCH.reject()
        AutoSelectAdmission.check(jsonCandidate)
        if (XrayBalancerPlan.hasDefinitions(jsonCandidate)) {
            require(requireNotNull(jsonReader).nextClean() == '\u0000') { "Unexpected content after Xray JSON" }
            require(allowAutoSelectDefinitions) { ProxyEntity.AUTO_SELECT_NOT_READY }
            com.niefigger.hub.fmt.internal.AutoSelectValidator.checkJson(normalized, envelope = true)
            val input = requireNotNull(jsonCandidate)
            val result = if (review == null) XrayAutoSelectDefinition.parseExplicit(input, fileName) { audit?.validated() }
            else XrayAutoSelectDefinition.review(input, fileName) { report ->
                audit?.reviewed(report)
                review(report)
            }
            onXrayProfiles?.invoke()
            return result
        }
        if (XrayJsonImport.recognizes(jsonCandidate)) {
            require(requireNotNull(jsonReader).nextClean() == '\u0000') { "Unexpected content after Xray JSON" }
            return XrayJsonImport.parse(requireNotNull(jsonCandidate), fileName, onXrayChains).also { onXrayProfiles?.invoke() }
        }

        if (MasqueImport.containsMasque(jsonCandidate)) {
            require(requireNotNull(jsonReader).nextClean() == '\u0000') { "Unexpected content after MASQUE JSON" }
            return SubscriptionJsonParser.parseJSON(requireNotNull(jsonCandidate), fileName)
                .takeIf { it.isNotEmpty() }
        }

        if (allowAutoSelectDefinitions && jsonReader != null) {
            // A JSON string containing YAML keywords or share links is never another document.
            val root = requireNotNull(jsonCandidate)
            return SubscriptionJsonParser.parseSubscription(root, fileName).takeIf { it.isNotEmpty() }
        }
        if (normalized.contains("proxies:")) {

            // clash & meta

            try {

                return SubscriptionClashParser.parse(normalized, proxies)
            } catch (e: YAMLException) {
                if (allowAutoSelectDefinitions) throw e
                Logs.w(e)
            }
        } else if (normalized.contains("[Interface]", ignoreCase = true)) {
            // wireguard
            try {
                proxies.addAll(parseWireGuard(normalized).map {
                    if (it.name.isNullOrBlank()) it.name = ProfileJsonNames.fileName(fileName).orEmpty()
                    it
                })
                return proxies
            } catch (e: Exception) {
                if (allowAutoSelectDefinitions) throw e
                Logs.w(e)
            }
        }

        if (jsonCandidate is JSONObject || jsonCandidate is JSONArray) {
            try {
                SubscriptionJsonParser.parseJSON(jsonCandidate, fileName).takeIf { it.isNotEmpty() }?.let { return it }
            } catch (ignored: Exception) {
            }
        }

        // Plain share links must not depend on Base64 decoding. Only try
        // decoding when the original text did not contain importable links.
        parseProxies(normalized).takeIf { it.isNotEmpty() }?.let { return it }

        if (allowAutoSelectDefinitions) return null // already unwrapped within the layer budget
        val compact = normalized.filterNot { it.isWhitespace() }
        val decoded = runCatching { Base64Codec.decode(compact) }
            .recoverCatching { Base64Codec.decodeUrl(compact) }
            .getOrNull()?.toString(Charsets.UTF_8)
            // Preserve historical Android decoder compatibility for unusual inputs.
            ?: runCatching { normalized.decodeBase64UrlSafe() }.getOrNull()
        if (!decoded.isNullOrBlank() && decoded != normalized) {
            val decodedText = decoded.trim().removePrefix("\uFEFF").trim()
            val reader = structuredReader(decodedText)
            if (reader != null) {
                val candidate = readCandidate(reader)
                AutoSelectAdmission.check(candidate)
                if (XrayBalancerPlan.hasDefinitions(candidate)) {
                    require(reader.nextClean() == '\u0000') { "Unexpected content after Xray JSON" }
                    require(allowAutoSelectDefinitions) { ProxyEntity.AUTO_SELECT_NOT_READY }
                    com.niefigger.hub.fmt.internal.AutoSelectValidator.checkJson(decodedText, envelope = true)
                    return XrayAutoSelectDefinition.parseExplicit(requireNotNull(candidate), fileName).also { onXrayProfiles?.invoke() }
                }
                if (XrayJsonImport.recognizes(candidate)) {
                    require(reader.nextClean() == '\u0000') { "Unexpected content after Xray JSON" }
                    return XrayJsonImport.parse(requireNotNull(candidate), fileName, onXrayChains)
                        .also { onXrayProfiles?.invoke() }
                }
            }
            parseProxies(decodedText)
                .takeIf { it.isNotEmpty() }?.let { return it }
        }

        return null
    }

    fun parseWireGuard(conf: String): List<WireGuardBean> {
        val result = com.niefigger.hub.fmt.wireguard.WireGuardConf.parseWithWarnings(conf)
        result.warnings.forEach { Logs.w(it) }
        return listOf(result.bean)
    }
}
