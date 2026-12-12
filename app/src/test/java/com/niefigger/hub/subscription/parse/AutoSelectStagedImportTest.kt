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
            val manual = com.niefigger.hub.ui.qr.QrImportPayload.parse(text)
            assertTrue(manual.managed)
            assertEquals(bean.definition, (manual.beans.single() as AutoSelectBean).definition)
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

    @Test fun malformedOrAmbiguousJsonNeverRecoversEmbeddedLinks() = runBlocking {
        val link = "vless://00000000-0000-4000-8000-000000000001@one.example.org:443?type=tcp#Fixture"
        val escaped = fixture().toString().replace("\"balancers\"", "\"b" + "\\u0061" + "lancers\"")
        val malformed = escaped.dropLast(1) + ",\"embedded\":\"$link\""
        val wrongRouting = fixture().apply { put("routing", JSONArray()) }.toString()
        val wrongRules = fixture().apply {
            getJSONObject("routing").remove("balancers")
            getJSONObject("routing").put("rules", JSONObject().put("balancerTag", "auto"))
        }.toString()
        val duplicate = fixture().toString().dropLast(1) + ",\"routing\":{}}"
        val unknown = JSONObject().put("embedded", link).toString()
        for (source in listOf(malformed, wrongRouting, wrongRules, duplicate, unknown)) {
            for (body in listOf(source, Base64.getEncoder().encodeToString(source.toByteArray()))) {
                val result = runCatching { SubscriptionFormatParser.parseRaw(body, allowAutoSelectDefinitions = true) }
                assertTrue(result.isFailure || result.getOrNull().isNullOrEmpty())
            }
        }
        for (body in listOf(escaped, Base64.getEncoder().encodeToString(escaped.toByteArray()))) {
            assertTrue(requireNotNull(SubscriptionFormatParser.parseRaw(body,
                allowAutoSelectDefinitions = true)).single() is AutoSelectBean)
        }
    }

    @Test fun mixedIndependentProfilesAndGroupsRetainOrderAndFailTogether() = runBlocking {
        val ordinary = fixture().getJSONArray("outbounds").getJSONObject(0)
            .put("remarks", "Ordinary fixture")
        val mixed = JSONArray().put(ordinary).put(fixture()).put(ordinary)
        val beans = requireNotNull(SubscriptionFormatParser.parseRaw(mixed.toString(),
            allowAutoSelectDefinitions = true))
        assertEquals(listOf("Ordinary fixture", "Auto fixture", "Ordinary fixture"), beans.map { it.name })
        assertTrue(beans[0] is VMessBean && beans[1] is AutoSelectBean && beans[2] is VMessBean)
        mixed.put(JSONObject().put("unexpected", true))
        assertTrue(runCatching { SubscriptionFormatParser.parseRaw(mixed.toString(),
            allowAutoSelectDefinitions = true) }.isFailure)
    }

    @Test fun aggregateMemberBudgetCoversIndependentConfigurations() {
        val group = fixture()
        val outbounds = group.getJSONArray("outbounds")
        val original = outbounds.getJSONObject(0)
        for (i in 3..1023) {
            outbounds.put(JSONObject(original.toString()).put("tag", "proxy-$i"))
        }
        val mixed = JSONArray()
        repeat(5) { mixed.put(group) }
        assertTrue(runCatching { XrayAutoSelectDefinition.parseExplicit(mixed) }.isFailure)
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

    @Test fun validAutoSelectBypassesForceResolve() = runBlocking {
        val bean = XrayAutoSelectDefinition.prepare(fixture()).single()
        val settings = SubscriptionBean().apply { initializeDefaultValues(); forceResolve = true }
        val result = run {
            SubscriptionPreparation.prepare(listOf(bean), ProxyGroup(id = 8), settings) { _, _ ->
                error("Unsupported definition must not reach resolver")
            }
        }
        assertSame(bean, result.beans.single())
    }

    @Test fun manualImportPreservesAllFourStrategiesAndBothMonitors() = runBlocking {
        val shared = fixture()
        val routing = shared.getJSONObject("routing")
        for (strategy in listOf("random", "roundRobin")) {
            routing.getJSONArray("balancers").put(JSONObject()
                .put("tag", strategy).put("selector", JSONArray().put("proxy"))
                .put("strategy", JSONObject().put("type", strategy)))
            routing.getJSONArray("rules").put(JSONObject().put("balancerTag", strategy))
        }
        val documents = JSONArray().put(shared).put(XrayAutoSelectDefinitionTest().fixture())
        val result = com.niefigger.hub.ui.qr.QrImportPayload.parse(documents.toString())
        assertTrue(result.managed)
        val definitions = result.beans.map { JSONObject((it as AutoSelectBean).definition) }
        assertEquals(listOf("leastPing", "random", "roundRobin", "leastLoad"),
            definitions.map { it.getJSONObject("strategy").getString("type") })
        assertEquals(listOf("OBSERVATORY", "OBSERVATORY", "OBSERVATORY", "BURST"),
            definitions.map { it.getString("monitorKind") })
        assertEquals(14, definitions.last().getJSONArray("members").length())
        assertTrue(definitions.all { it.getString("fallbackPolicy") == "fail-closed" })
    }
}
