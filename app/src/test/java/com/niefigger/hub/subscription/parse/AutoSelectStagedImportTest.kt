package com.niefigger.hub.subscription.parse

import com.niefigger.hub.bg.root.BootInputRevision
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.AutoSelectRuntime
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.subscription.refresh.SubscriptionPreparation
import com.niefigger.hub.subscription.refresh.SubscriptionRefreshPolicy
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class AutoSelectStagedImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fixture(host: String = "one.example.org", name: String = "Auto fixture") = JSONObject("""{
        "remarks":"$name",
        "outbounds":[{"tag":"proxy","protocol":"vless","settings":{"address":"$host","port":443,"id":"00000000-0000-4000-8000-000000000001"}},
          {"tag":"proxy-2","protocol":"vless","settings":{"address":"two.example.org","port":443,"id":"00000000-0000-4000-8000-000000000001"}},
          {"tag":"direct","protocol":"freedom"}],
        "routing":{"balancers":[{"tag":"auto","selector":["proxy"],"strategy":{"type":"leastPing"},"fallbackTag":"direct"}],
          "rules":[{"network":"tcp,udp","balancerTag":"auto"}]},
        "observatory":{"subjectSelector":["proxy"],"probeURL":"https://example.org/204"}
    }""")

    @Test fun explicitGroupsSurvivePlainAndEncodedJsonWithoutFlattening() = runBlocking {
        val source = fixture().toString()
        val encoded = Base64.getEncoder().encodeToString(source.toByteArray(Charsets.UTF_8))
        val urlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(source.toByteArray(Charsets.UTF_8))
        val wrapped = encoded.chunked(76).joinToString("\n")
        for (text in listOf(source, encoded, urlSafe, wrapped)) {
            val bean = requireNotNull(SubscriptionFormatParser.parseRaw(text,
                allowAutoSelectDefinitions = true)).single() as AutoSelectBean
            assertEquals("Auto fixture", bean.name)
            assertEquals(2, JSONObject(bean.definition).getJSONArray("members").length())
            assertEquals(ProxyEntity.AUTO_SELECT_NOT_READY,
                runCatching { SubscriptionFormatParser.parseRaw(text) }.exceptionOrNull()?.message)
        }
        assertTrue(runCatching { XrayJsonImport.parse(fixture()) }.isFailure)
        assertTrue(runCatching { SubscriptionJsonParser.parseJSON(fixture()) }.isFailure)
    }

    @Test fun multipleConfigurationsAreIndependentAndInvalidGroupFailsWholeResponse() = runBlocking {
        val input = JSONArray().put(fixture()).put(fixture("other.example.org", "Other"))
        val beans = requireNotNull(SubscriptionFormatParser.parseRaw(input.toString(),
            allowAutoSelectDefinitions = true))
        assertEquals(listOf("Auto fixture", "Other"), beans.map { it.name })
        assertTrue(beans.all { it is AutoSelectBean })
        val broken = fixture()
        broken.getJSONObject("routing").remove("balancers")
        input.put(broken)
        assertTrue(runCatching { SubscriptionFormatParser.parseRaw(input.toString(),
            allowAutoSelectDefinitions = true) }.isFailure)
    }

    @Test fun nativeGroupCannotFallThroughToFlatProfiles() = runBlocking {
        val raw = """{"outbounds":[{"type":"auto_select","tag":"auto"},{"type":"socks","server":"127.0.0.1","server_port":1}]}"""
        for (text in listOf(raw, Base64.getEncoder().encodeToString(raw.toByteArray()))) {
            assertEquals(ProxyEntity.AUTO_SELECT_NOT_READY,
                runCatching { SubscriptionFormatParser.parseRaw(text, allowAutoSelectDefinitions = true) }.exceptionOrNull()?.message)
        }
        assertTrue(runCatching { SubscriptionJsonParser.parseJSON(JSONObject(raw)) }.isFailure)
    }

    @Test fun loopbackLinkNeverBecomesInventedBalancer() = runBlocking {
        val link = "vless://00000000-0000-4000-8000-000000000001@127.0.0.1:443?type=tcp#Auto"
        val bean = requireNotNull(SubscriptionFormatParser.parseRaw(link,
            allowAutoSelectDefinitions = true)).single()
        assertTrue(bean is VMessBean)
        assertEquals("127.0.0.1", bean.serverAddress)
    }

    @Test fun rotatedMembershipMatchesExistingRowAndResetsStalePing() {
        val old = ProxyEntity(id = 42, groupId = 8, tx = 123, rx = 456, ping = 50, status = 1)
            .putBean(XrayAutoSelectDefinition.prepare(fixture()).single())
        val boot = BootInputRevision(tmp.newFolder("inputs"))
        val revision = requireNotNull(boot.capture())
        val first = AutoSelectRuntime.generate(old.autoSelectBean!!, old.id, "proxy", mutableListOf(), false, false, "")
        val rotated = fixture("rotated.example.org")
        rotated.getJSONArray("outbounds").remove(1)
        val next = XrayAutoSelectDefinition.prepare(rotated).single()
        val plan = SubscriptionRefreshPolicy.match(listOf(old), listOf(next))
        assertSame(old, plan.entries.single().previous)
        assertTrue(plan.removed.isEmpty())
        assertTrue(boot.change { SubscriptionRefreshPolicy.applyMatchedUpdate(old, next) })
        assertFalse(boot.matches(revision))
        val rebuilt = AutoSelectRuntime.generate(old.autoSelectBean!!, old.id, "proxy", mutableListOf(), false, false, "")
        assertEquals(2, first.ingress.size)
        assertEquals("one.example.org", first.ingress.first().serverAddress)
        assertEquals("rotated.example.org", rebuilt.ingress.single().serverAddress)
        assertEquals(42L, old.id)
        assertEquals(123L, old.tx)
        assertEquals(456L, old.rx)
        assertEquals(0, old.ping)
        assertEquals(0, old.status)
        assertEquals(next.definition, old.autoSelectBean!!.definition)
    }

    @Test fun unsupportedRuntimeStopsPreparationBeforeResolverOrPersistence() = runBlocking {
        val bean = XrayAutoSelectDefinition.prepare(fixture()).single()
        val settings = SubscriptionBean().apply { initializeDefaultValues(); forceResolve = true }
        val result = runCatching {
            SubscriptionPreparation.prepare(listOf(bean), ProxyGroup(id = 8), settings) { _, _ ->
                error("Unsupported definition must not reach resolver")
            }
        }
        assertEquals(ProxyEntity.AUTO_SELECT_NOT_READY, result.exceptionOrNull()?.message)
    }
}
