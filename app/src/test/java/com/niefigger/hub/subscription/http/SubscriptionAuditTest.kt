package com.niefigger.hub.subscription.http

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
            group.replace("\"protocol\"", "\"streamSettings\":{\"network\":\"xhttp\"},\"protocol\"") to "UNSUPPORTED_TRANSPORT",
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

    @Test fun clashYamlUsesSameParserAfterDecoding() {
        val yaml = "proxies:\n  - {name: private, type: socks5, server: secret.example.org, port: 1080}"
        for (text in listOf(yaml, encode(yaml))) {
            val log = inspect(text)
            assertTrue(log, log.contains("physicalProfiles=1"))
            assertTrue(log.contains("detectedFormat=clash-yaml"))
        }
    }
}
