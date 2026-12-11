package com.niefigger.hub.subscription.http

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** Pure identity policy. No device identifiers are accepted from remote input. */
internal object SubscriptionDeviceIdentity {
    private fun uuid(namespace: String, value: String, scope: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((namespace + scope + ":" + value).toByteArray(Charsets.UTF_8))
        val buffer = ByteBuffer.wrap(digest)
        return UUID(buffer.long, buffer.long).toString()
    }

    // Preserve the exact v2 derivation for registered installations.
    fun legacy(androidId: String, scope: String): String =
        uuid("NieFiggerHub:subscription:v1:", androidId, scope)

    fun pseudonym(seed: String, scope: String): String =
        uuid("NieFiggerHub:subscription:installation:v2:", seed, scope)

    fun isUuid(value: String): Boolean = runCatching {
        UUID.fromString(value).toString() == value
    }.getOrDefault(false)

    fun choose(existing: String?, legacyCandidate: Boolean, scope: String,
               legacyId: () -> String?, seed: () -> String): String {
        if (existing != null) {
            require(isUuid(existing)) { "Invalid stored subscription identity" }
            return existing
        }
        if (legacyCandidate) {
            legacyId()?.takeIf { it.isNotBlank() }?.let { return legacy(it, scope) }
        }
        return pseudonym(seed(), scope)
    }
}
