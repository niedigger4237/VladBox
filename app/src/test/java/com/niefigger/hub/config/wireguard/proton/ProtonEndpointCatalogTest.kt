package com.niefigger.hub.config.wireguard.proton

import org.junit.Assert.*
import org.junit.Test
import com.niefigger.hub.config.wireguard.proton.ProtonEndpointCatalog as Catalog

class ProtonEndpointCatalogTest {
    private val key = "CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg="
    private fun row(ip: String = "192.0.2.1", tls: String = "198.51.100.1",
                    status: Int = 1, ports: String = "[443,8443]") = """
        {"tier":2,"logical_status":1,"Status":$status,"EntryIP":"$ip",
         "X25519PublicKey":"$key","EntryPerProtocol":{
         "WireGuardTLS":{"IPv4":"$tls","Ports":$ports}}}
    """.trimIndent()
    private fun parse(vararg rows: String) = Catalog.parse(
        """{"schema_version":1,"records":[${rows.joinToString(",")}]}""")
    private fun resolve(rows: List<Catalog.Record>, host: String = "192.0.2.1",
                        peer: String = key, transport: Catalog.Transport = Catalog.Transport.STEALTH,
                        defaults: List<Int> = emptyList(), port: Int? = null) =
        Catalog.resolve(rows, host, peer, transport, defaults, port)

    @Test fun transportAddressAndExplicitPort() {
        val result = resolve(parse(row()), port = 8443)
        assertEquals(Catalog.State.MATCH, result.state)
        assertEquals("198.51.100.1", result.host)
        assertEquals(8443, result.port)
    }
    @Test fun alsoMatchesTransportAddress() {
        assertEquals(Catalog.State.MATCH, resolve(parse(row()), host = "198.51.100.1", port = 443).state)
    }
    @Test fun requiresBothKeyAndIp() {
        assertEquals(Catalog.State.NO_MATCH, resolve(parse(row()), host = "203.0.113.1").state)
        assertEquals(Catalog.State.NO_MATCH, resolve(parse(row()), peer = "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc=").state)
    }
    @Test fun conflictingMatchesRejected() {
        assertEquals(Catalog.State.AMBIGUOUS, resolve(parse(row(), row(tls = "198.51.100.2"))).state)
    }
    @Test fun offlineRejected() {
        assertEquals(Catalog.State.OFFLINE, resolve(parse(row(status = 0))).state)
    }
    @Test fun invalidExplicitAddressDoesNotFallback() {
        assertEquals(Catalog.State.INVALID_ENDPOINT, resolve(parse(row(tls = "not-ip"))).state)
    }
    @Test fun missingTransportUsesCommonAddressButNeedsPorts() {
        val records = parse(row())
        val unresolved = resolve(records, transport = Catalog.Transport.TCP)
        assertEquals(Catalog.State.PORT_REQUIRED, unresolved.state)
        val result = resolve(records, transport = Catalog.Transport.TCP, defaults = listOf(443))
        assertEquals("192.0.2.1", result.host)
        assertEquals(443, result.port)
    }
    @Test fun multiplePortsRequireSelection() {
        assertEquals(Catalog.State.PORT_REQUIRED, resolve(parse(row())).state)
        assertEquals(Catalog.State.PORT_REQUIRED, resolve(parse(row()), port = 80).state)
    }
    @Test fun absentPortsUseSuppliedDefaults() {
        val result = resolve(parse(row(ports = "null")), defaults = listOf(443))
        assertEquals(Catalog.State.MATCH, result.state)
        assertEquals(443, result.port)
    }
    @Test fun unknownSchemaRejected() {
        try {
            Catalog.parse("""{"schema_version":2,"records":[]}""")
            fail("Expected invalid schema")
        } catch (_: IllegalArgumentException) {}
    }
}
