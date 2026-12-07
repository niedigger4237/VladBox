package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.DNSOptions
import com.niefigger.hub.SingBoxOptions.DNSRule_DefaultOptions
import com.niefigger.hub.SingBoxOptions.RouteOptions
import com.niefigger.hub.SingBoxOptions.RuleSet
import org.junit.Assert.*
import org.junit.Test

class ManagedDnsRulesTest {
    @Test fun orderedRulesAndRemotePause() {
        val direct = ManagedDnsRules.Rule(name = "Direct", domains = "example.org")
        val remote = ManagedDnsRules.Rule(name = "Remote", domains = "example.net", target = "dns-remote")
        val block = ManagedDnsRules.Rule(name = "Block AAAA", queries = "aaaa", target = "block")
        val disabled = direct.copy(id = "disabled", enabled = false)
        val rules = ManagedDnsRules.decode(ManagedDnsRules.encode(listOf(remote, direct, block, disabled)))
        assertEquals(listOf("dns-remote", "dns-direct", null), ManagedDnsRules.options(rules, true).map { it.server })
        val generated = ManagedDnsRules.options(rules, false)
        assertEquals(2, generated.size)
        assertEquals(listOf("example.org"), generated.first().domain_suffix)
        assertEquals("NXDOMAIN", generated.last().rcode)
        assertEquals(listOf("AAAA"), generated.last().query_type)
    }
    @Test fun noEmptyMatchAndValidDomains() {
        assertTrue(runCatching { ManagedDnsRules.validate(ManagedDnsRules.Rule(name = "Empty")) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.validate(ManagedDnsRules.Rule(name = "Bad", domains = "https://example.org")) }.isFailure)
        val exact = ManagedDnsRules.Rule(name = "Exact", domains = "EXAMPLE.ORG.", match = "exact")
        assertEquals(listOf("example.org"), ManagedDnsRules.options(listOf(exact), true).single().domain)
    }
    @Test fun taggedEvaluateAndRespond() {
        val evaluate = ManagedDnsRules.Rule(id = "one", name = "Evaluate", domains = "example.org", operation = "evaluate")
        val respond = ManagedDnsRules.Rule(name = "Respond", operation = "respond", responseFrom = "one",
            responseCode = "NOERROR", responseCidrs = "192.0.2.0/24, 2001:db8::/32")
        val generated = ManagedDnsRules.options(listOf(evaluate, respond), true)
        assertEquals("evaluate", generated[0].action)
        assertEquals("nf-eval-one", generated[0]._hack_config_map["tag"])
        assertEquals("respond", generated[1].action)
        assertNull(generated[1].server)
        assertEquals("nf-eval-one", generated[1]._hack_config_map["match_response"])
        assertEquals("NOERROR", generated[1]._hack_config_map["response_rcode"])
        assertEquals(listOf("192.0.2.0/24", "2001:db8::/32"), generated[1]._hack_config_map["ip_cidr"])
        assertTrue(runCatching { ManagedDnsRules.encode(listOf(respond, evaluate)) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.encode(listOf(evaluate.copy(enabled = false), respond)) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.encode(listOf(respond)) }.isFailure)
        assertTrue(ManagedDnsRules.options(listOf(evaluate.copy(target = "dns-remote"), respond), false).isEmpty())
    }
    @Test fun oldJsonAndInvalidResponseFilters() {
        val old = """[{"id":"old","name":"Old","enabled":true,"domains":"example.org","match":"suffix","queries":"","target":"dns-direct"}]"""
        assertEquals("route", ManagedDnsRules.options(ManagedDnsRules.decode(old), true).single().action)
        val invalid = ManagedDnsRules.Rule(name = "Invalid", domains = "example.org", responseCode = "NXDOMAIN")
        assertTrue(runCatching { ManagedDnsRules.validate(invalid) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.validate(invalid.copy(responseFrom = "one", responseCidrs = "300.0.0.1/24")) }.isFailure)
    }
    @Test fun queryOptionsAreOptionalAndRoundTrip() {
        val base = ManagedDnsRules.Rule(name = "Default", domains = "example.org")
        val plain = ManagedDnsRules.options(listOf(base), true).single()
        assertNull(plain.disable_cache)
        assertFalse(plain._hack_config_map.containsKey("timeout"))
        assertFalse(plain._hack_config_map.containsKey("rewrite_ttl"))
        val tuned = base.copy(queryTimeout = "5s", rewriteTtl = 0L, cacheMode = "no_optimistic", removeClientSubnet = true)
        val restored = ManagedDnsRules.decode(ManagedDnsRules.encode(listOf(tuned))).single()
        assertEquals(tuned, restored)
        val result = ManagedDnsRules.options(listOf(restored), true).single()
        assertEquals("5s", result._hack_config_map["timeout"])
        assertEquals(0L, result._hack_config_map["rewrite_ttl"])
        assertEquals(true, result._hack_config_map["disable_optimistic_cache"])
        assertEquals(true, result._hack_config_map["remove_client_subnet"])
        assertNull(result.disable_cache)
        val eval = ManagedDnsRules.options(listOf(tuned.copy(operation = "evaluate", cacheMode = "no_cache")), true).single()
        assertEquals("evaluate", eval.action)
        assertEquals(true, eval.disable_cache)
        assertFalse(eval._hack_config_map.containsKey("disable_optimistic_cache"))
    }
    @Test fun invalidQueryOptionsRejected() {
        val base = ManagedDnsRules.Rule(name = "Rule", domains = "example.org")
        assertTrue(runCatching { ManagedDnsRules.validate(base.copy(rewriteTtl = -1)) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.validate(base.copy(rewriteTtl = 4294967296L)) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.validate(base.copy(queryTimeout = "0s")) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.validate(base.copy(target = "block", cacheMode = "no_cache")) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.validate(base.copy(operation = "respond", responseFrom = "one", rewriteTtl = 60L)) }.isFailure)
    }
    @Test fun systemDnsAndSrsCopy() {
        val rule = ManagedDnsRules.copyDomainConditions("Direct Geosite",
            "geosite:category-ru\ngeosite:yandex\nfull:example.org\ndomain:example.net\nkeyword:test")
        assertEquals("dns-local", rule.target)
        assertEquals(listOf("geosite:category-ru", "geosite:yandex"), ManagedDnsRules.ruleSets(rule))
        val result = ManagedDnsRules.options(listOf(rule), true).single()
        assertEquals("dns-local", result.server)
        assertEquals(listOf("example.org"), result.domain)
        assertEquals(listOf("example.net"), result.domain_suffix)
        assertEquals(listOf("test"), result.domain_keyword)
        assertEquals(listOf("geosite:category-ru", "geosite:yandex"), result.rule_set)
        val srsOnly = rule.copy(domains = "")
        assertEquals("dns-local", ManagedDnsRules.options(listOf(srsOnly), false).single().server)
        assertTrue(runCatching { ManagedDnsRules.validate(srsOnly.copy(srs = listOf("geoip:ru"))) }.isFailure)
    }

    @Test fun bootstrapIsPausedWithItsDependentResponse() {
        val eval = ManagedDnsRules.Rule(id = "bootstrap", name = "Bootstrap", domains = "example.org",
            target = "dns-bootstrap", operation = "evaluate")
        val respond = ManagedDnsRules.Rule(name = "Respond", operation = "respond", responseFrom = "bootstrap")
        assertTrue(ManagedDnsRules.options(listOf(eval, respond), true, false).isEmpty())
        assertEquals("dns-bootstrap", ManagedDnsRules.options(listOf(eval, respond), false, true).first().server)
    }
    @Test fun explicitRuntimeTypePreservesStoredRulesAndSrs() {
        val json = """[{"id":"saved","name":"Direct Geosite","enabled":true,"domains":"","match":"suffix","queries":"","target":"dns-local","srs":["geosite:category-ru","geosite:yandex"]}]"""
        val rule = ManagedDnsRules.decode(json).single()
        assertEquals("saved", rule.id)
        assertEquals("dns-local", rule.target)
        assertEquals(listOf("geosite:category-ru", "geosite:yandex"), rule.srs)
        assertEquals(rule, ManagedDnsRules.decode(ManagedDnsRules.encode(listOf(rule))).single())
        assertTrue(ManagedDnsRules.decode("[]").isEmpty())
        assertEquals("System DNS", RouteDnsChoice.label(RouteDnsChoice.update("", "dns-local")))
    }
    @Test fun geoIpResponseRulesUseExistingAssetsAndPrivateMatch() {
        val pair = ManagedDnsRules.fromDestinationIp("Direct IP", "geoip:ru\ngeoip:private\n203.0.113.0/24",
            "dns-direct", "dns-local")
        val restored = ManagedDnsRules.decode(ManagedDnsRules.encode(pair))
        assertEquals(pair, restored)
        assertEquals(listOf("geoip:ru"), ManagedDnsRules.assetRuleSets(restored.last()))
        val options = ManagedDnsRules.options(restored, true)
        assertEquals("evaluate", options.first().action)
        assertEquals("dns-local", options.last().server)
        assertEquals(listOf("geoip:ru"), options.last().rule_set)
        assertEquals("nf-eval-${pair.first().id}", options.last()._hack_config_map["match_response"])
        assertEquals(true, options.last()._hack_config_map["ip_is_private"])
        assertEquals(listOf("203.0.113.0/24"), options.last()._hack_config_map["ip_cidr"])
        assertTrue(runCatching { ManagedDnsRules.validate(restored.last().copy(responseFrom = null)) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.validate(restored.last().copy(srs = listOf("geosite:ru"))) }.isFailure)
    }

    @Test fun responseAddressFiltersCannotWidenDomainConditions() {
        val evaluate = ManagedDnsRules.Rule(id = "candidate", name = "Evaluate",
            domains = "example.org", operation = "evaluate")
        val response = ManagedDnsRules.Rule(name = "Response", operation = "respond", responseFrom = evaluate.id)
        val filters = listOf(
            response.copy(responseIp = "any"),
            response.copy(responseIp = "private"),
            response.copy(responseCidrs = "203.0.113.0/24"),
            response.copy(responseCidrs = "2001:db8::/32"),
            response.copy(responseSrs = listOf("geoip:ru")),
            response.copy(responseSrs = listOf("geoip:private"))
        )
        for (filter in filters) {
            assertTrue(runCatching { ManagedDnsRules.validate(filter.copy(domains = "example.org")) }.isFailure)
            assertTrue(runCatching { ManagedDnsRules.validate(filter.copy(srs = listOf("geosite:ru"))) }.isFailure)
            assertEquals("respond", ManagedDnsRules.options(listOf(evaluate, filter), true).last().action)
        }
        // Response code and query type are separate native AND conditions.
        val codeOnly = response.copy(domains = "example.org", responseCode = "NOERROR", queries = "A")
        assertEquals("respond", ManagedDnsRules.options(listOf(evaluate, codeOnly), true).last().action)
        val scoped = response.copy(responseIp = "private", queries = "A, AAAA")
        assertEquals(listOf("A", "AAAA"), ManagedDnsRules.options(listOf(evaluate, scoped), true).last().query_type)
    }

    @Test fun ipWizardUpdatesExistingPairInPlace() {
        val input = "geoip:ru\ngeoip:private"
        val pair = ManagedDnsRules.fromDestinationIp("Direct IP", input, "dns-direct", "dns-local")
        val original = listOf(pair.first().copy(queryTimeout = "5s"), pair.last().copy(rewriteTtl = 60L))
        val updated = ManagedDnsRules.saveDestinationIp(original, "Direct IP", "geoip:private, geoip:ru", "dns-remote", "dns-direct")
        assertEquals(listOf(original.first().copy(target = "dns-remote"), original.last().copy(target = "dns-direct")), updated)
        assertEquals(updated, ManagedDnsRules.saveDestinationIp(updated, "Direct IP", input, "dns-remote", "dns-direct"))
    }

    @Test fun ipWizardRejectsAmbiguousOrChangedPairs() {
        val pair = ManagedDnsRules.fromDestinationIp("Direct IP", "geoip:ru", "dns-direct", "dns-local")
        val duplicate = ManagedDnsRules.fromDestinationIp("Direct IP", "geoip:ru", "dns-direct", "dns-local")
        assertTrue(runCatching { ManagedDnsRules.existingDestinationIpPair(pair + duplicate, "Direct IP", "geoip:ru") }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.existingDestinationIpPair(pair, "Direct IP", "geoip:private") }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.existingDestinationIpPair(pair.take(1), "Direct IP", "geoip:ru") }.isFailure)
    }

    @Test fun directValidationRejectsDuplicateIdsAndOversizedLists() {
        val rule = ManagedDnsRules.Rule(id = "same", name = "Rule", domains = "example.org")
        val duplicate = listOf(rule, rule.copy(name = "Duplicate"))
        assertTrue(runCatching { ManagedDnsRules.validateOrder(duplicate) }.isFailure)
        assertTrue(runCatching { ManagedDnsRules.options(duplicate, true) }.isFailure)
        val oversized = (0..256).map { rule.copy(id = "id-$it") }
        assertTrue(runCatching { ManagedDnsRules.validateOrder(oversized) }.isFailure)
    }

    @Test fun planPreservesOrderAndReportsUnavailableEvaluateWithoutRebinding() {
        val remote = ManagedDnsRules.Rule(id = "remote", name = "Remote", queries = "A", operation = "evaluate", target = "dns-remote")
        val response = ManagedDnsRules.Rule(id = "response", name = "Respond", operation = "respond", responseFrom = remote.id, target = "dns-bootstrap")
        val bootstrap = ManagedDnsRules.Rule(id = "bootstrap", name = "Bootstrap", domains = "example.org", target = "dns-bootstrap")
        val direct = ManagedDnsRules.Rule(id = "direct", name = "Direct", domains = "example.net")
        val rules = listOf(remote, response, bootstrap, direct)
        val paused = ManagedDnsRules.plan(rules, false, false)
        assertEquals(listOf(direct), paused.active)
        assertEquals(mapOf(remote.id to ManagedDnsRules.Pause.REMOTE_UNAVAILABLE,
            response.id to ManagedDnsRules.Pause.EVALUATE_UNAVAILABLE,
            bootstrap.id to ManagedDnsRules.Pause.BOOTSTRAP_UNAVAILABLE), paused.paused)
        val resumed = ManagedDnsRules.plan(rules, true, false)
        assertEquals(listOf(remote, response, direct), resumed.active)
        assertEquals(listOf("evaluate", "respond", "route"), ManagedDnsRules.options(resumed).map { it.action })
        assertNull(ManagedDnsRules.options(resumed)[1].server)
        assertEquals(rules, ManagedDnsRules.plan(rules, true, true).active)
    }

    @Test fun wizardRefusesManuallyChangedConditionsButPreservesTuning() {
        val input = "geoip:ru"
        val pair = ManagedDnsRules.fromDestinationIp("IP", input, "dns-direct", "dns-local")
        for (modified in listOf(
            listOf(pair.first().copy(domains = "example.org"), pair.last()),
            listOf(pair.first().copy(logicalMode = "not"), pair.last()),
            listOf(pair.first(), pair.last().copy(responseCode = "NOERROR"))
        )) {
            assertTrue(runCatching { ManagedDnsRules.saveDestinationIp(modified, "IP", input, "dns-remote", "dns-direct") }.isFailure)
        }
        val tuned = listOf(pair.first().copy(queryTimeout = "5s"), pair.last())
        assertEquals("5s", ManagedDnsRules.saveDestinationIp(tuned, "IP", input, "dns-remote", "dns-direct").first().queryTimeout)
    }


    @Test fun appendPreservesExplicitOrderAndRegistersOnlyMissingActiveAssets() {
        val evaluate = ManagedDnsRules.Rule(id = "entry", name = "entry", operation = "evaluate",
            srs = listOf("geosite:ru", "geosite:private"))
        val respond = ManagedDnsRules.Rule(id = "reply", name = "reply", operation = "respond", responseFrom = evaluate.id,
            responseSrs = listOf("geoip:ru", "geoip:private"))
        val last = ManagedDnsRules.Rule(id = "last", name = "last", domains = "example.org",
            srs = listOf("geosite:private"), target = "block")
        val disabled = ManagedDnsRules.Rule(id = "disabled", name = "disabled", enabled = false, srs = listOf("geosite:disabled"))
        val dns = DNSOptions().apply { rules = mutableListOf() }
        val route = RouteOptions().apply {
            rule_set = mutableListOf(RuleSet().apply { tag = "geosite:ru" })
        }
        val calls = mutableListOf<List<String>>()
        ManagedDnsRules.appendTo(dns, route,
            ManagedDnsRules.encode(listOf(evaluate, respond, last, disabled)), true, true,
            { tags, additions ->
                calls.add(tags)
                assertTrue(dns.rules.isEmpty())
                tags.forEach { name -> additions.add(RuleSet().apply { tag = name }) }
            }) { _, _ -> error("Unexpected pause") }
        assertEquals(listOf(listOf("geosite:private", "geoip:ru")), calls)
        assertEquals(listOf("geosite:ru", "geosite:private", "geoip:ru"), route.rule_set.map { it.tag })
        val generated = dns.rules.filterIsInstance<DNSRule_DefaultOptions>()
        assertEquals(listOf("evaluate", "respond", "predefined"), generated.map { it.action })
        assertEquals("nf-eval-entry", generated[1]._hack_config_map["match_response"])
        assertEquals(true, generated[1]._hack_config_map["ip_is_private"])
        assertEquals("NXDOMAIN", generated[2].rcode)
    }

    @Test fun appendPausesUnavailableRulesAndDoesNotRegisterTheirAssets() {
        val remote = ManagedDnsRules.Rule(id = "remote", name = "remote", operation = "evaluate",
            srs = listOf("geosite:remote"), target = "dns-remote")
        val reply = ManagedDnsRules.Rule(id = "reply", name = "reply", operation = "respond",
            responseFrom = remote.id, responseSrs = listOf("geoip:ru"))
        val bootstrap = ManagedDnsRules.Rule(id = "bootstrap", name = "bootstrap", srs = listOf("geosite:bootstrap"),
            target = "dns-bootstrap")
        val direct = ManagedDnsRules.Rule(id = "direct", name = "direct", domains = "example.org")
        val dns = DNSOptions().apply { rules = mutableListOf() }
        val route = RouteOptions().apply { rule_set = mutableListOf() }
        val pauses = mutableListOf<Pair<String, ManagedDnsRules.Pause>>()
        ManagedDnsRules.appendTo(dns, route,
            ManagedDnsRules.encode(listOf(remote, reply, bootstrap, direct)), false, false,
            { _, _ -> error("Paused assets must not be registered") }) { id, reason -> pauses.add(id to reason) }
        assertEquals(listOf("remote" to ManagedDnsRules.Pause.REMOTE_UNAVAILABLE,
            "reply" to ManagedDnsRules.Pause.EVALUATE_UNAVAILABLE,
            "bootstrap" to ManagedDnsRules.Pause.BOOTSTRAP_UNAVAILABLE), pauses)
        assertTrue(route.rule_set.isEmpty())
        assertEquals("dns-direct", (dns.rules.single() as DNSRule_DefaultOptions).server)
    }

    @Test fun failedAssetRegistrationDoesNotAppendDnsRulesOrPartialRouteAssets() {
        val dns = DNSOptions().apply { rules = mutableListOf() }
        val route = RouteOptions().apply { rule_set = mutableListOf(RuleSet().apply { tag = "existing" }) }
        val rule = ManagedDnsRules.Rule(name = "Asset registration failure", srs = listOf("geosite:ru", "geosite:private"))
        val error = runCatching {
            ManagedDnsRules.appendTo(dns, route, ManagedDnsRules.encode(listOf(rule)), true, true,
                { tags, additions ->
                    additions.add(RuleSet().apply { tag = tags.first() })
                    error("missing asset")
                }) { _, _ -> error("Unexpected pause") }
        }.exceptionOrNull()
        assertEquals("missing asset", error?.message)
        assertTrue(dns.rules.isEmpty())
        assertEquals(listOf("existing"), route.rule_set.map { it.tag })
    }
}
