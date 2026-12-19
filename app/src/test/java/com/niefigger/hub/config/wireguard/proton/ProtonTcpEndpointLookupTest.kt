package com.niefigger.hub.config.wireguard.proton

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtonTcpEndpointLookupTest {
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
        val client = ProtonTcpEndpointLookup(request = { method, path, session ->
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
        val client = ProtonTcpEndpointLookup(request = { _, path, _ ->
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
        val invalid = ProtonTcpEndpointLookup(request = { _, path, _ ->
            if (path == "auth/v4/sessions") JSONObject("""{"UID":"fixture","AccessToken":"fixture"}""")
            else catalog(server(tcp = """{"IPv4":"$target","Ports":[65536]}"""))
        })
        assertNull(invalid.lookup(source, peer).host)
    }

    @Test fun networkErrorReturnsNoEndpointAndDoesNotCacheFailure() {
        var count = 0
        val client = ProtonTcpEndpointLookup(request = { _, _, _ ->
            count++; throw java.io.IOException("synthetic")
        })
        repeat(2) {
            val failure = client.lookup(source, peer)
            assertEquals(ProtonTcpEndpointLookup.Status.UNAVAILABLE, failure.status)
            assertNull(failure.host)
        }
        assertEquals(2, count)
    }
}
