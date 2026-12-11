package com.niefigger.hub.util.encoding

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** java.util.Base64 is unavailable on Android 21–25 and is not core-library desugared. */
@OptIn(ExperimentalEncodingApi::class)
internal object Base64Codec {
    private const val STANDARD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL_SAFE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val standardDecoder = Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
    private val urlDecoder = Base64.UrlSafe.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
    private val urlEncoder = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun decode(text: String): ByteArray = decode(text, standardDecoder, STANDARD)
    fun decodeUrl(text: String): ByteArray = decode(text, urlDecoder, URL_SAFE)

    fun encode(bytes: ByteArray): String = Base64.encode(bytes)
    fun encodeUrlWithoutPadding(bytes: ByteArray): String = urlEncoder.encode(bytes)

    private fun decode(text: String, codec: Base64, alphabet: String): ByteArray {
        val symbols = text.indexOf('=').let { if (it < 0) text.length else it }
        val unusedBits = when (symbols % 4) {
            2 -> 4
            3 -> 2
            else -> return codec.decode(text)
        }
        val last = alphabet.indexOf(text[symbols - 1])
        if (last < 0) return codec.decode(text)
        val canonical = (last shr unusedBits) shl unusedBits
        if (canonical == last) return codec.decode(text)
        // The previous Java decoder accepted unused bits in the last symbol.
        // Keep that input compatibility and let the codec enforce alphabet and padding.
        return codec.decode(text.replaceRange(symbols - 1, symbols, alphabet[canonical].toString()))
    }
}
