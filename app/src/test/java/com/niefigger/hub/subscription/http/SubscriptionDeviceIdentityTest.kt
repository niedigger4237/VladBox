package com.niefigger.hub.subscription.http

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

class SubscriptionDeviceIdentityTest {
    private val scope = "https://example.org:443"

    @Test fun newIdentityDoesNotReadAndroidIdAndIsStablePerOrigin() {
        fun create(origin: String) = SubscriptionDeviceIdentity.choose(null, false, origin,
            { error("New identity must not read Android ID") }, { "fixture-installation" })
        val id = create(scope)
        assertTrue(SubscriptionDeviceIdentity.isUuid(id))
        assertEquals(id, create(scope))
        assertNotEquals(id, create("https://other.example:443"))
        assertNotEquals(id, create("https://example.org:8443"))
    }

    @Test fun savedIdentityAlwaysWins() {
        val existing = UUID.randomUUID().toString()
        assertEquals(existing, SubscriptionDeviceIdentity.choose(existing, true, scope,
            { error("Already assigned") }, { error("Already assigned") }))
    }

    @Test fun migrationPreservesExactPreviousDerivation() {
        val previous = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256")
            .digest(("NieFiggerHub:subscription:v1:" + scope + ":fixture-id").toByteArray(Charsets.UTF_8)))
        val expected = UUID(previous.long, previous.long).toString()
        assertEquals(expected, SubscriptionDeviceIdentity.choose(null, true, scope,
            { "fixture-id" }, { error("Legacy ID is available") }))
    }

    @Test fun missingLegacyIdentityUsesInstallationSeed() {
        assertEquals(SubscriptionDeviceIdentity.pseudonym("fixture", scope),
            SubscriptionDeviceIdentity.choose(null, true, scope, { null }, { "fixture" }))
    }
}
