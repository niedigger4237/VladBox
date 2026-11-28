package io.nekohasekai.sagernet.bg

import org.junit.Assert.*
import org.junit.Test

class UpstreamDnsSnapshotTest {
    private val original = UpstreamDnsSnapshot(listOf("192.0.2.1", "192.0.2.2"), false, null)

    @Test fun initialAndUnchangedSnapshotsDoNotTriggerRefresh() {
        assertFalse(UpstreamDnsSnapshot.changed(null, original))
        assertFalse(UpstreamDnsSnapshot.changed(original, null))
        assertFalse(UpstreamDnsSnapshot.changed(original, original.copy()))
    }

    @Test fun resolverAddressOrderAndPrivateDnsChangesTriggerRefresh() {
        assertTrue(UpstreamDnsSnapshot.changed(original, original.copy(servers = listOf("192.0.2.3"))))
        assertTrue(UpstreamDnsSnapshot.changed(original, original.copy(servers = original.servers.reversed())))
        assertTrue(UpstreamDnsSnapshot.changed(original, original.copy(servers = emptyList())))
        assertTrue(UpstreamDnsSnapshot.changed(original, original.copy(privateDnsActive = true)))
        val privateDns = original.copy(privateDnsActive = true, privateDnsName = "dns.example")
        assertTrue(UpstreamDnsSnapshot.changed(privateDns, privateDns.copy(privateDnsName = "other.example")))
    }
}
