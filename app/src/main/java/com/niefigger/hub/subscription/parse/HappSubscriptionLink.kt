package com.niefigger.hub.subscription.parse

import java.net.URI
import java.net.URLDecoder
import com.niefigger.hub.R
import com.niefigger.hub.util.android.app

/** Unwrap public Happ add links without altering the embedded subscription token. */
internal object HappSubscriptionLink {
    sealed class Result {
        data class Url(val value: String) : Result()
        object Encrypted : Result()
        object Invalid : Result()
    }

    fun recognizes(text: String): Boolean = text.startsWith("happ://", ignoreCase = true)

    fun isEncrypted(text: String): Boolean = recognizes(text) &&
        text.substring(7).substringBefore('/').matches(Regex("crypt(?:[2-5]|o)?", RegexOption.IGNORE_CASE))

    fun parse(text: String, keys: HappKeyProvider = HappKeyProvider.None): Result {
        if (!recognizes(text)) return Result.Invalid
        val rest = text.substring(7)
        val action = rest.substringBefore('/')
        if (action.matches(Regex("crypt(?:[2-5]|o)?", RegexOption.IGNORE_CASE))) {
            // Preserve the existing unsupported-format diagnosis when no key source is configured.
            if (keys === HappKeyProvider.None) return Result.Encrypted
            return when (val decrypted = HappDecryptor.decrypt(text, keys)) {
                is HappDecryptor.Result.Plaintext -> validateUrl(decrypted.value)
                HappDecryptor.Result.Invalid -> Result.Invalid
                HappDecryptor.Result.NoKey, HappDecryptor.Result.Unsupported -> Result.Encrypted
            }
        }
        if (!action.equals("add", ignoreCase = true) || '/' !in rest) return Result.Invalid
        val payload = rest.substringAfter('/')
        val url = if (payload.startsWith("http://", true) || payload.startsWith("https://", true)) {
            payload
        } else {
            if (!payload.matches(Regex("https?%3a%2f%2f.*", RegexOption.IGNORE_CASE))) return Result.Invalid
            try {
                URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                return Result.Invalid
            }
        }
        return validateUrl(url)
    }

    private fun validateUrl(url: String): Result {
        if (url.any { it.isWhitespace() || it.isISOControl() }) return Result.Invalid
        val uri = try { URI(url) } catch (_: Exception) { return Result.Invalid }
        if (!(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.port !in -1..65535 ||
            uri.port == 0) return Result.Invalid
        return Result.Url(url)
    }

    /** Messages contain neither the input link nor the parser's exception. */
    fun resolve(text: String, keys: HappKeyProvider = HappKeyProvider.None): String = when (val result = parse(text, keys)) {
        is Result.Url -> result.value
        Result.Encrypted -> error(app.getString(R.string.happ_encrypted_subscription))
        Result.Invalid -> error(app.getString(R.string.happ_invalid_subscription))
    }
}
