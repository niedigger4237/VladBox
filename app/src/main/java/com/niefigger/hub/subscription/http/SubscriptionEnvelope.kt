package com.niefigger.hub.subscription.http

import com.niefigger.hub.fmt.internal.DefinitionProblem
import com.niefigger.hub.util.encoding.Base64Codec

/** Decode only a complete body. Never look for links or encoded strings inside JSON fields. */
internal class SubscriptionEnvelope private constructor(val text: String, val layers: Int) {
    companion object {
        private fun normalize(text: String) = text.trim().removePrefix("\uFEFF").trim()

        fun read(body: String): SubscriptionEnvelope {
            if (body.length > SubscriptionBodyLimit.MAX_BYTES || body.toByteArray().size > SubscriptionBodyLimit.MAX_BYTES)
                DefinitionProblem.LIMIT_EXCEEDED.reject()
            var text = normalize(body)
            var layers = 0
            while (text.isNotEmpty() && text.all { it.isWhitespace() || it in 'A'..'Z' || it in 'a'..'z' ||
                    it in '0'..'9' || it in "+/=_-" }) {
                val compact = text.filterNot(Char::isWhitespace)
                val decoded = try {
                    if ('-' in compact || '_' in compact) Base64Codec.decodeUrl(compact) else Base64Codec.decode(compact)
                } catch (_: IllegalArgumentException) { break }
                if (decoded.isEmpty()) break
                if (++layers > 2) DefinitionProblem.LIMIT_EXCEEDED.reject()
                text = normalize(decoded.decodeToString(throwOnInvalidSequence = true))
            }
            return SubscriptionEnvelope(text, layers)
        }
    }
}
