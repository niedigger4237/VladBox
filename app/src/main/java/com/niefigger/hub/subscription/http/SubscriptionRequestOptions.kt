package com.niefigger.hub.subscription.http

import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.nio.ByteBuffer

internal object SubscriptionRequestOptions {
    private val allowed = mapOf("accept" to "Accept", "accept-language" to "Accept-Language")

    private fun parse(text: String): Map<String, String> {
        require(text.length <= 2048)
        val result = linkedMapOf<String, String>()
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            require(':' in line)
            val name = allowed[line.substringBefore(':').trim().lowercase(Locale.ROOT)] ?: error("Unsupported header")
            val value = line.substringAfter(':').trim()
            require(value.length in 1..512 && value.all { it.code in 32..126 })
            require(result.put(name, value) == null)
        }
        return result
    }

    fun validHeaders(text: String): Boolean = runCatching { parse(text) }.isSuccess

    private fun origin(link: String): String? = runCatching {
        val uri = URI(link)
        require(uri.scheme.equals("https", true) && uri.rawUserInfo == null && !uri.host.isNullOrBlank())
        require(uri.port in -1..65535 && uri.port != 0)
        "https://" + uri.host.lowercase(Locale.ROOT) + ":" + if (uri.port == -1) 443 else uri.port
    }.getOrNull()

    private fun id(value: String, origin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(("NieFiggerHub:subscription:v1:" + origin + ":" + value).toByteArray(Charsets.UTF_8))
        val buffer = ByteBuffer.wrap(digest)
        return UUID(buffer.long, buffer.long).toString()
    }

    fun build(link: String, custom: String, sendId: Boolean, sendInfo: Boolean, insecure: Boolean,
              androidId: () -> String?, osVersion: () -> String, model: () -> String): Map<String, String> {
        if (insecure) return emptyMap()
        val scope = origin(link) ?: return emptyMap()
        val headers = parse(custom).toMutableMap()
        if (sendId) androidId()?.takeIf { it.isNotBlank() }?.let { headers["X-HWID"] = id(it, scope) }
        if (sendInfo) {
            headers["X-Device-OS"] = "Android"
            fun safe(value: String) = value.filter { it.code in 32..126 }.take(128).trim()
            safe(osVersion()).takeIf { it.isNotEmpty() }?.let { headers["X-Ver-OS"] = it }
            safe(model()).takeIf { it.isNotEmpty() }?.let { headers["X-Device-Model"] = it }
        }
        return headers
    }
}
