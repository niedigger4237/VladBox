package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinition
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinitionTest
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.util.encoding.Base64Codec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutoSelectRefreshRetentionTest {
    private fun group() = XrayAutoSelectDefinition.prepare(XrayAutoSelectDefinitionTest().fixture()).single()

    private fun row(id: Long, bean: AutoSelectBean = group()) =
        ProxyEntity(id = id, groupId = 7, tx = 123, rx = 456, ping = 70, status = 1)
            .putBean(bean).apply { uuid = "stable-fixture"; error = "old result" }

    @Test fun flatProviderResponseCannotReplaceExistingAutoSelect() = runBlocking {
        val existing = row(42)
        val before = KryoConverters.serialize(existing)
        val links = (1..27).joinToString("\n") { i ->
            val host = if (i <= 2) "127.0.0.1" else "node$i.example.org"
            val port = if (i == 2) 8443 else 443
            "vless://00000000-0000-4000-8000-000000000001@$host:$port#Fixture$i"
        }
        for (body in listOf(links, Base64Codec.encode(links.toByteArray()))) {
            val parsed = requireNotNull(SubscriptionFormatParser.parseRaw(body, allowAutoSelectDefinitions = true))
            assertEquals(27, parsed.size)
            assertTrue(parsed.none { it is AutoSelectBean })
            val plan = SubscriptionRefreshPolicy.match(listOf(existing), parsed)
            assertTrue(plan.removesAutoSelect)
            assertSame(existing, plan.removed.single())
            assertArrayEquals(before, KryoConverters.serialize(existing))
        }
    }

    @Test fun actualMembershipRotationPreservesIdentityAndTraffic() {
        val existing = row(42)
        val source = XrayAutoSelectDefinitionTest().fixture()
        source.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("settings").put("address", "rotated.example.org")
        val rotated = XrayAutoSelectDefinition.prepare(source).single()
        val plan = SubscriptionRefreshPolicy.match(listOf(existing), listOf(rotated))
        assertFalse(plan.removesAutoSelect)
        assertTrue(plan.removed.isEmpty())
        assertSame(existing, plan.entries.single().previous)
        assertTrue(SubscriptionRefreshPolicy.applyMatchedUpdate(existing, rotated))
        assertEquals(42L, existing.id)
        assertEquals("stable-fixture", existing.uuid)
        assertEquals(123L, existing.tx)
        assertEquals(456L, existing.rx)
        assertEquals(0, existing.ping)
        assertEquals(0, existing.status)
        assertNull(existing.error)
    }

    @Test fun missingGroupInOtherwiseValidResponseFailsRetention() {
        val first = row(42)
        val second = row(43, group().apply { name = "Second fixture" })
        val plan = SubscriptionRefreshPolicy.match(listOf(first, second), listOf(group()))
        assertTrue(plan.removesAutoSelect)
        assertEquals(listOf(43L), plan.removed.map { it.id })
        assertSame(first, plan.entries.single().previous)
    }

    @Test fun unchangedGroupDoesNotResetResults() {
        val existing = row(42)
        val plan = SubscriptionRefreshPolicy.match(listOf(existing), listOf(group()))
        assertFalse(plan.removesAutoSelect)
        assertFalse(SubscriptionRefreshPolicy.applyMatchedUpdate(existing, plan.entries.single().bean))
        assertEquals(70, existing.ping)
        assertEquals(1, existing.status)
    }

    @Test fun reusedTagWithDifferentNameAndCredentialsCannotInheritCounters() {
        val existing = row(56)
        val doc = XrayAutoSelectDefinitionTest().fixture().put("remarks", "Another document")
        doc.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings")
            .put("address", "other.example.org")
        val incoming = XrayAutoSelectDefinition.prepare(doc).single()
        val plan = SubscriptionRefreshPolicy.match(listOf(existing), listOf(incoming))
        assertTrue(plan.removesAutoSelect)
        assertNull(plan.entries.single().previous)
        assertEquals(123L, existing.tx)
    }
}
