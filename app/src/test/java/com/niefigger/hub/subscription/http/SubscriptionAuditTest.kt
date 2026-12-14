package com.niefigger.hub.subscription.http

import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.util.encoding.Base64Codec
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubscriptionAuditTest {
    private val uri = "vless://00000000-0000-4000-8000-000000000001@127.0.0.1:443#private"
    private val server = """{"tag":"relay","protocol":"vless","settings":{"address":"secret.example.org",
        "port":443,"id":"00000000-0000-4000-8000-000000000001"}}"""
    private val group = """{"remarks":"private","outbounds":[$server],"routing":{
        "balancers":[{"tag":"branch","selector":["relay"],"strategy":{"type":"random"}}],
        "rules":[{"balancerTag":"branch"}]}}"""

    private fun encode(body: String) = Base64Codec.encodeUrlWithoutPadding((" \uFEFF " + body).toByteArray())
        .chunked(44).joinToString("\r\n")

    private fun inspect(body: String, strict: Boolean = false): String = runBlocking {
        val audit = SubscriptionAudit(7, if (strict) 1 else 0, false)
        audit.response(body, "text/html; token=private")
        try {
            val rows = requireNotNull(SubscriptionFormatParser.parseRaw(body, allowAutoSelectDefinitions = true,
                audit = audit, requireXray = strict))
            require(rows.isNotEmpty())
            audit.accepted(rows)
        } catch (e: Exception) {
            audit.failed(e)
        }
        audit.summary().also { log ->
            for (secret in listOf("private", "secret.example.org", "127.0.0.1", "00000000-", "branch", "relay"))
                assertFalse(log, log.contains(secret))
        }
    }

    @Test fun nestedMixedXrayRegardlessOfMediaType() {
        val raw = "[$group,$server,$group]"
        val body = encode(encode(raw))
        assertEquals(raw, SubscriptionFormatNegotiation.xrayDocument(body))
        val log = inspect(body, true)
        for (field in listOf("sourceId=7", "configuredFormat=XRAY_JSON", "requestedFormat=UNCHANGED",
            "detectedFormat=xray-json", "responseContentType=html", "responseBytes=${body.toByteArray().size}",
            "encodingLayers=2", "documentCount=3", "physicalProfiles=1", "detectedBalancerDefinitions=2",
            "acceptedBalancerDefinitions=2", "unsupportedBalancerDefinitions=0", "result=PARSED"))
            assertTrue(log, log.contains(field))
        assertEquals(2, SubscriptionPayloadShape.inspect(body).fullXray)
    }

    @Test fun flatResponseRemainsFlat() {
        for (text in listOf(uri, encode(uri), encode(encode(uri)))) {
            val log = inspect(text)
            assertTrue(log, log.contains("NO_STRUCTURED_DEFINITIONS"))
            assertTrue(log.contains("loopbackProfiles=1"))
            assertTrue(log.contains("acceptedBalancerDefinitions=0"))
            assertTrue(inspect(text, true).contains("FORMAT_MISMATCH"))
        }
    }

    @Test fun classifyWithoutLeakingInputOrDroppingBadSibling() {
        val invalid = listOf(
            group.replace("random","weightedRoundRobin") to "UNSUPPORTED_STRATEGY",
            group.replace("\"random\"", "\"random\",\"settings\":{\"weights\":[4]}") to "UNSUPPORTED_STRATEGY_SETTINGS",
            group.replace("\"protocol\"", "\"streamSettings\":{\"network\":\"missing-transport\"},\"protocol\"") to "UNSUPPORTED_TRANSPORT",
            group.replace("\"protocol\"", "\"streamSettings\":{\"network\":\"xhttp\"},\"protocol\"") to "XHTTP_MODE",
            group.replace("\"random\"", "\"leastPing\"") to "INCOMPLETE_MONITOR_COVERAGE",
            group.replace("[\"relay\"]", "[\"missing\"]") to "INVALID_MEMBER_REFERENCE",
            group.replace("\"rules\"", "\"rules\":[],\"rules\"") to "INVALID_DEFINITION"
        )
        for ((doc, code) in invalid) {
            val log = inspect("[$group,$doc]")
            assertTrue(log, log.contains("unsupportedCapabilities=$code "))
            assertTrue(log.contains("acceptedBalancerDefinitions=0"))
            assertTrue(log.contains("result=REJECTED"))
        }
    }

    @Test fun rejectWrappedErrorsAndLimitViolations() {
        for (bad in listOf("<html>\n$uri\n</html>", """{"error":"$uri"}""", """{"message":"proxies: $uri"}""",
            """{"version":1,"servers":[]}""", "$group trailing", "[$group,{}]")) {
            assertTrue(inspect(encode(bad)).contains("result=REJECTED"))
        }
        for (bad in listOf(encode(encode(encode(group))), "[".repeat(30) + group + "]".repeat(30),
            JSONArray(List(1025) { JSONObject(group) }).toString())) {
            val log = inspect(bad)
            assertTrue(log, log.contains("LIMIT_EXCEEDED"))
        }
    }

    @Test fun observerSpellingAndRepeatedCostsHaveExplicitSemantics() = runBlocking {
        val doc = JSONObject(group)
        val costs = JSONArray("""[{"match":"relay","value":3},{"match":"relay","value":7}]""")
        doc.getJSONObject("routing").getJSONArray("balancers").getJSONObject(0)
            .put("strategy", JSONObject().put("type","leastLoad").put("settings",JSONObject().put("costs",costs)))
        val monitor = JSONObject().put("subjectSelector",JSONArray().put("relay"))
            .put("probeURL","https://probe.example.org/204")
        doc.put("observatory", monitor)
        val bean = requireNotNull(SubscriptionFormatParser.parseRaw(doc.toString(),
            allowAutoSelectDefinitions = true)).single() as AutoSelectBean
        val plan = AutoSelectValidator.validate(bean)
        assertEquals("https://probe.example.org/204", plan.observer?.get("destination"))
        val rules = plan.load?.get("costs") as List<*>
        assertEquals(listOf(3.0,7.0), rules.map { (it as Map<*,*>)["value"] })
        monitor.put("probeUrl", monitor.remove("probeURL"))
        val alias = requireNotNull(SubscriptionFormatParser.parseRaw(doc.toString(),
            allowAutoSelectDefinitions = true)).single() as AutoSelectBean
        assertEquals(bean.definition, alias.definition)
        val restored = com.niefigger.hub.fmt.KryoConverters.deserializeBackup(AutoSelectBean(), com.niefigger.hub.fmt.KryoConverters.serialize(alias))
        val runtime = com.niefigger.hub.fmt.AutoSelectRuntime.generate(restored, 101, "main",
            mutableListOf(), false, false, "")
        val probe = runtime.outbounds.first()._hack_config_map["observer"] as Map<*, *>
        assertEquals(plan.monitor.destination, probe["destination"])
        assertEquals(listOf(3.0,7.0), plan.policy!!.costs!!.map { it.value })
        monitor.put("probeURL", monitor.get("probeUrl"))
        assertTrue(inspect(doc.toString()).contains("result=PARSED"))
        monitor.put("probeURL", "https://other.example.org/204")
        assertTrue(inspect(doc.toString()).contains("UNSUPPORTED_OBSERVER"))
    }

    @Test fun unvalidatedSiblingsAreNotReportedAsUnsupported() {
        val log = inspect("[$group," + group.replace("random","weightedRandom") + ",$group]")
        assertTrue(log, log.contains("validatedDefinitions=1 uncheckedDefinitions=1"))
        assertTrue(log.contains("unsupportedBalancerDefinitions=1"))
        assertTrue(log.contains("acceptedBalancerDefinitions=0"))
    }

    @Test fun mixedMembersKeepIndependentStrategiesThroughCredentialRotation() = runBlocking {
        val source = JSONObject(group)
        val members = source.getJSONArray("outbounds")
        members.put(JSONObject("""{"tag":"relay-b","protocol":"http","settings":{"address":"b.example.org","port":8080}}"""))
        val routing = source.getJSONObject("routing")
        val strategies = listOf("random","roundRobin","leastPing","leastLoad")
        for ((i, strategy) in strategies.withIndex()) {
            val tag = "branch-$i"
            routing.getJSONArray("balancers").put(i, JSONObject().put("tag",tag)
                .put("selector",JSONArray().put("relay")).put("strategy", JSONObject().put("type",strategy)))
            routing.getJSONArray("rules").put(i, JSONObject().put("balancerTag",tag))
        }
        source.put("observatory",JSONObject().put("subjectSelector",JSONArray().put("relay")))
        suspend fun parse() = requireNotNull(SubscriptionFormatParser.parseRaw(source.toString(),
            allowAutoSelectDefinitions = true)).map { it as AutoSelectBean }
        val original = parse()
        assertEquals(strategies, original.map { AutoSelectValidator.validate(it).algorithm.name })
        val rows = original.mapIndexed { i, bean ->
            com.niefigger.hub.database.ProxyEntity(id = i+1L, groupId = 9, tx = i+10L).putBean(bean)
        }
        members.getJSONObject(0).getJSONObject("settings").put("id","00000000-0000-4000-8000-000000000002")
        source.put("outbounds", JSONArray().put(members.get(1)).put(members.get(0)))
        routing.getJSONArray("balancers").getJSONObject(0).getJSONObject("strategy").put("type","leastPing")
        val changed = parse().reversed()
        val matched = com.niefigger.hub.subscription.refresh.SubscriptionRefreshPolicy.match(rows, changed)
        assertFalse(matched.removesAutoSelect)
        assertEquals(rows.reversed().map { it.tx }, matched.entries.map { it.previous?.tx })
        val plan = AutoSelectValidator.validate(changed.last())
        assertEquals(listOf("http","vless"), plan.members.map { it.capabilities.protocol })
        assertFalse(plan.members.first().capabilities.udp)
        assertEquals("leastPing",plan.algorithm.name)
    }

    @Test fun genericJsonRejectsErrorObjectsAndUnknownSiblings() {
        val ss = """{"server":"secret.example.org","server_port":443,"method":"aes-128-gcm","password":"private"}"""
        val error = """{"method":"GET","error":"private"}"""
        assertTrue(inspect(ss).contains("physicalProfiles=1"))
        assertTrue(inspect(error).contains("result=REJECTED"))
        assertTrue(inspect("[$ss,$error]").contains("result=REJECTED"))
        assertTrue(inspect("[$ss,{}]").contains("result=REJECTED"))
    }

    @Test fun clashYamlUsesSameParserAfterDecoding() {
        val yaml = "proxies:\n  - {name: private, type: socks5, server: secret.example.org, port: 1080}"
        for (text in listOf(yaml, encode(yaml))) {
            val log = inspect(text)
            assertTrue(log, log.contains("physicalProfiles=1"))
            assertTrue(log.contains("detectedFormat=clash-yaml"))
        }
    }
}
