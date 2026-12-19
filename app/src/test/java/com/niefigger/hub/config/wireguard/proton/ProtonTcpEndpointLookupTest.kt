package com.niefigger.hub.config.wireguard.proton

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtonTcpEndpointLookupTest {
    private fun fixture(block: (String, String, ProtonTcpEndpointLookup.Session?) -> JSONObject):
        (ProtonTcpEndpointLookup.ApiHost, String, String, ProtonTcpEndpointLookup.Session?) -> ProtonTcpEndpointLookup.Reply =
        { _, method, path, session -> ProtonTcpEndpointLookup.Reply(200, block(method, path, session)) }

    private val peer = "CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg="
    private val other = "CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk="
    private val source = "192.0.2.10"
    private val target = "198.51.100.20"

    private fun server(ip: String = source, key: String = peer,
                       tcp: String = """{"IPv4":"$target","Ports":[443,8443]}""",
                       status: Int = 1) =
        """{"EntryIP":"192.0.2.9","X25519PublicKey":"$key","Status":$status,
            "EntryPerProtocol":{"WireGuardUDP":{"IPv4":"$ip"},"WireGuardTCP":$tcp}}"""
    private fun catalog(vararg servers: String) =
        JSONObject("""{"StatusID":"synthetic","LogicalServers":[{"Tier":2,"Servers":[${servers.joinToString(",")}]}]}""")
    private fun match(vararg servers: String) = ProtonTcpEndpointLookup.match(catalog(*servers), source, peer)

    @Test fun matchesBothSourceIpAndPeerAndUsesProtocolSpecificPorts() {
        val found = match(server(), server(key = other), server(ip = "192.0.2.11"))
        assertEquals(ProtonTcpEndpointLookup.Status.FOUND, found.status)
        assertEquals(target, found.host)
        assertEquals(listOf(443, 8443), found.ports)
        assertEquals(ProtonTcpEndpointLookup.Status.NO_MATCH, match(server(key = other)).status)
        assertEquals(ProtonTcpEndpointLookup.Status.NO_MATCH, match(server(ip = "192.0.2.11")).status)
        assertEquals(target, ProtonTcpEndpointLookup.match(catalog(server()), "192.0.2.9", peer).host)
    }

    @Test fun noFallbackToUdpAndAmbiguousOrOfflineCannotSelect() {
        assertEquals(ProtonTcpEndpointLookup.Status.INVALID, match(server(tcp = "null")).status)
        assertEquals(ProtonTcpEndpointLookup.Status.INVALID, match(server(tcp = """{"IPv4":"example.com","Ports":[443]}""")).status)
        assertEquals(ProtonTcpEndpointLookup.Status.OFFLINE, match(server(status = 0)).status)
        assertEquals(ProtonTcpEndpointLookup.Status.AMBIGUOUS,
            match(server(), server(tcp = """{"IPv4":"198.51.100.21","Ports":[443]}""")).status)
        assertEquals(ProtonTcpEndpointLookup.Status.INVALID,
            match(server(tcp = """{"IPv4":"$target","Ports":[]}""")).status)
    }

    @Test fun missingPortsUseOnlyClientConfigAndCacheExpires() {
        var clock = 1000L
        val requests = mutableListOf<String>()
        val client = ProtonTcpEndpointLookup(request = fixture { method, path, session ->
            requests += path
            when (path) {
                "auth/v4/sessions" -> {
                    assertEquals("POST", method)
                    assertNull(session)
                    JSONObject("""{"Code":1000,"UID":"fixture-uid","AccessToken":"fixture-token"}""")
                }
                ProtonTcpEndpointLookup.LOGICALS -> {
                    assertEquals("fixture-uid", session?.uid)
                    catalog(server(tcp = """{"IPv4":"$target"}"""))
                }
                "vpn/v2/clientconfig" -> JSONObject("""{"DefaultPorts":{"WireGuard":{"UDP":[51820],"TCP":[8443]}}}""")
                else -> error("Unexpected request")
            }
        }, nowMs = { clock })
        val first = client.lookup(source, peer)
        assertEquals(listOf(8443), first.ports)
        assertFalse(first.cached)
        assertTrue(client.lookup(source, peer).cached)
        assertEquals(3, requests.size)
        clock += 15 * 60 * 1000L
        assertFalse(client.lookup(source, peer).cached)
        assertEquals(6, requests.size)
    }

    @Test fun malformedOrAbsentPortMetadataNeverInvents443() {
        val client = ProtonTcpEndpointLookup(request = fixture { _, path, _ ->
            when (path) {
                "auth/v4/sessions" -> JSONObject("""{"UID":"fixture","AccessToken":"fixture"}""")
                ProtonTcpEndpointLookup.LOGICALS -> catalog(server(tcp = """{"IPv4":"$target"}"""))
                else -> JSONObject("""{"DefaultPorts":{"WireGuard":{"UDP":[51820]}}}""")
            }
        })
        val result = client.lookup(source, peer)
        assertEquals(ProtonTcpEndpointLookup.Status.PORTS_UNAVAILABLE, result.status)
        assertEquals(target, result.host)
        assertTrue(result.ports.isEmpty())
        assertFalse(result.cached)
        val invalid = ProtonTcpEndpointLookup(request = fixture { _, path, _ ->
            if (path == "auth/v4/sessions") JSONObject("""{"UID":"fixture","AccessToken":"fixture"}""")
            else catalog(server(tcp = """{"IPv4":"$target","Ports":[65536]}"""))
        })
        assertNull(invalid.lookup(source, peer).host)
    }

    @Test fun networkErrorReturnsNoEndpointAndDoesNotCacheFailure() {
        var count = 0
        val client = ProtonTcpEndpointLookup(request = fixture { _, _, _ ->
            count++; throw java.io.IOException("synthetic")
        })
        repeat(2) {
            val failure = client.lookup(source, peer)
            assertEquals(ProtonTcpEndpointLookup.Status.UNAVAILABLE, failure.status)
            assertNull(failure.host)
        }
        assertEquals(4, count)
    }

    @Test fun guestEnvelopeAndFallbackDoNotReuseTokens() {
        assertEquals(0, JSONObject(ProtonTcpEndpointLookup.GUEST_BODY).getJSONObject("Payload").length())
        val hosts = mutableListOf<ProtonTcpEndpointLookup.ApiHost>()
        val client = ProtonTcpEndpointLookup(request = { host, method, path, session ->
            hosts += host
            if (host == ProtonTcpEndpointLookup.ApiHost.PRIMARY) {
                assertNull(session)
                throw java.net.UnknownHostException("secret-payload-should-not-leak")
            }
            val json = if (path == "auth/v4/sessions") {
                assertEquals("POST", method)
                assertNull(session)
                JSONObject("""{"Code":1000,"UID":"fixture-uid","AccessToken":"fixture-token","TokenType":"Bearer"}""")
            } else {
                assertEquals("fixture-uid", session?.uid)
                catalog(server())
            }
            ProtonTcpEndpointLookup.Reply(200, json)
        })
        val result = client.lookup(source, peer)
        assertEquals(ProtonTcpEndpointLookup.Status.FOUND, result.status)
        assertEquals(listOf(ProtonTcpEndpointLookup.ApiHost.PRIMARY, ProtonTcpEndpointLookup.ApiHost.LEGACY,
            ProtonTcpEndpointLookup.ApiHost.LEGACY), hosts)
        assertEquals(ProtonTcpEndpointLookup.Kind.DNS, result.trace.first().kind)
        val log = result.trace.joinToString("\n") { it.line() }
        assertFalse(log.contains("secret-payload"))
        assertFalse(log.contains("fixture-token"))
        assertFalse(log.contains(peer))
        assertFalse(log.contains(source))
        assertTrue(log.contains("http=200"))
    }

    @Test fun guest2064StopsWithoutEndpointOrAccountAssumption() {
        var calls = 0
        val client = ProtonTcpEndpointLookup(request = { host, _, path, session ->
            calls++
            assertEquals(ProtonTcpEndpointLookup.ApiHost.PRIMARY, host)
            assertEquals("auth/v4/sessions", path)
            assertNull(session)
            ProtonTcpEndpointLookup.Reply(400, JSONObject("""{"Code":2064,"Error":"sensitive fixture"}"""))
        })
        repeat(2) {
            val result = client.lookup(source, peer)
            assertEquals(ProtonTcpEndpointLookup.Status.GUEST_REJECTED_2064, result.status)
            assertNull(result.host)
            assertTrue(result.ports.isEmpty())
            assertFalse(result.cached)
            assertEquals(ProtonTcpEndpointLookup.Stage.GUEST, result.trace.first().stage)
            assertEquals(400, result.trace.first().http)
            assertEquals(2064, result.trace.first().api)
            assertFalse(result.trace.joinToString { it.line() }.contains("sensitive fixture"))
        }
        assertEquals(2, calls)
    }

    @Test fun catalog2064IsNotGuestRejection() {
        val result = ProtonTcpEndpointLookup(request = { _, _, path, _ ->
            if (path == "auth/v4/sessions")
                ProtonTcpEndpointLookup.Reply(200, JSONObject("""{"UID":"fixture","AccessToken":"fixture"}"""))
            else ProtonTcpEndpointLookup.Reply(400, JSONObject("""{"Code":2064}"""))
        }).lookup(source, peer)
        assertEquals(ProtonTcpEndpointLookup.Status.UNAVAILABLE, result.status)
        assertNull(result.host)
        assertEquals(ProtonTcpEndpointLookup.Stage.CATALOG, result.trace[1].stage)
    }

    @Test fun authAndRateLimitAndTlsNeverRetryAlternateHost() {
        for (http in listOf(401, 403, 422, 429)) {
            var calls = 0
            val client = ProtonTcpEndpointLookup(request = { _, _, _, _ ->
                calls++
                ProtonTcpEndpointLookup.Reply(http, JSONObject("""{"Code":9001,"Error":"redacted"}"""))
            })
            val result = client.lookup(source, peer)
            assertEquals(1, calls)
            assertNull(result.host)
            assertEquals(ProtonTcpEndpointLookup.Stage.GUEST, result.trace.first().stage)
            assertEquals(http, result.trace.first().http)
            assertEquals(9001, result.trace.first().api)
            assertFalse(result.trace.first().line().contains("redacted"))
        }
        var calls = 0
        val tls = ProtonTcpEndpointLookup(request = { _, _, _, _ ->
            calls++; throw javax.net.ssl.SSLHandshakeException("secret")
        }).lookup(source, peer)
        assertEquals(1, calls)
        assertEquals(ProtonTcpEndpointLookup.Kind.TLS, tls.trace.first().kind)
        assertFalse(tls.trace.first().line().contains("secret"))
    }

    @Test fun catalogAndClientConfigFailuresDistinguishStageAndKeepManualFallback() {
        val client = ProtonTcpEndpointLookup(request = fixture { _, path, _ ->
            when (path) {
                "auth/v4/sessions" -> JSONObject("""{"UID":"fixture","AccessToken":"fixture"}""")
                ProtonTcpEndpointLookup.LOGICALS -> catalog(server(tcp = """{"IPv4":"$target"}"""))
                else -> throw java.net.SocketTimeoutException("sensitive")
            }
        })
        val result = client.lookup(source, peer)
        assertEquals(ProtonTcpEndpointLookup.Status.PORTS_UNAVAILABLE, result.status)
        assertEquals(target, result.host)
        assertTrue(result.ports.isEmpty())
        assertTrue(result.trace.any { it.stage == ProtonTcpEndpointLookup.Stage.PORTS && it.kind == ProtonTcpEndpointLookup.Kind.TIMEOUT })
        val invalid = ProtonTcpEndpointLookup(request = fixture { _, path, _ ->
            if (path == "auth/v4/sessions") JSONObject("""{"UID":"fixture","AccessToken":"fixture"}""")
            else JSONObject("""{"unexpected":"schema"}""")
        }).lookup(source, peer)
        assertNull(invalid.host)
        assertTrue(invalid.trace.any { it.stage == ProtonTcpEndpointLookup.Stage.CATALOG && it.kind == ProtonTcpEndpointLookup.Kind.SCHEMA })
    }

    @Test fun catalogNetworkFailureCreatesFreshGuestOnLegacyAndApiDenialStops() {
        var guestCount = 0
        val client = ProtonTcpEndpointLookup(request = { host, _, path, session ->
            val json = if (path == "auth/v4/sessions") {
                assertNull(session)
                guestCount++
                JSONObject().put("UID", host.name).put("AccessToken", "fixture-" + host.name)
            } else {
                assertEquals(host.name, session?.uid)
                assertEquals("fixture-" + host.name, session?.token)
                if (host == ProtonTcpEndpointLookup.ApiHost.PRIMARY) throw java.net.SocketTimeoutException()
                catalog(server())
            }
            ProtonTcpEndpointLookup.Reply(200, json)
        })
        assertEquals(ProtonTcpEndpointLookup.Status.FOUND, client.lookup(source, peer).status)
        assertEquals(2, guestCount)
        var count = 0
        val rejected = ProtonTcpEndpointLookup(request = { _, _, _, _ ->
            count++
            ProtonTcpEndpointLookup.Reply(200, JSONObject("""{"Code":9001,"Error":"secret"}"""))
        }).lookup(source, peer)
        assertEquals(1, count)
        assertEquals(ProtonTcpEndpointLookup.Status.ACCESS_DENIED, rejected.status)
        assertEquals(ProtonTcpEndpointLookup.Kind.API, rejected.trace.first().kind)
        assertEquals(9001, rejected.trace.first().api)
    }
}
