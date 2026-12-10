package com.niefigger.hub.bg

import org.junit.Assert.*
import org.junit.Test

class NetworkTransitionPolicyTest {
    private data class NetworkIdentity(val handle: Long)
    private val wifi = NetworkIdentity(100)
    private val mobile = NetworkIdentity(200)

    @Test fun lossRequiresEstablishedBaselineAndIsReportedOnce() {
        assertFalse(NetworkTransitionPolicy.lossStarted(null, false))
        assertFalse(NetworkTransitionPolicy.lossStarted(null, true))
        assertTrue(NetworkTransitionPolicy.lossStarted(wifi, false))
        assertFalse(NetworkTransitionPolicy.lossStarted(wifi, true))
    }

    @Test fun initialNetworkIsOnlyBaselineEvenWithAnInterfaceName() {
        assertFalse(NetworkTransitionPolicy.physicalChanged(null, wifi, null, "wlan0", false))
        assertFalse(NetworkTransitionPolicy.physicalChanged(null, wifi, null, "wlan0", true))
        assertFalse(NetworkTransitionPolicy.validationRegained(null, wifi, null, "wlan0", false, false, true))
    }

    @Test fun usesNetworkEqualityRatherThanReferenceIdentity() {
        val equivalent = wifi.copy()
        assertNotSame(wifi, equivalent)
        assertFalse(NetworkTransitionPolicy.physicalChanged(wifi, equivalent, "wlan0", "wlan0", false))
        assertTrue(NetworkTransitionPolicy.validationRegained(wifi, equivalent, "wlan0", "wlan0", false, false, true))
    }

    @Test fun differentHandleOrInterfaceRequiresPhysicalRefresh() {
        assertTrue(NetworkTransitionPolicy.physicalChanged(wifi, mobile, "wlan0", "rmnet0", false))
        assertTrue(NetworkTransitionPolicy.physicalChanged(wifi, mobile, "wlan0", "wlan0", false))
        assertTrue(NetworkTransitionPolicy.physicalChanged(wifi, wifi, "wlan0", "rmnet0", false))
        assertTrue(NetworkTransitionPolicy.physicalChanged(wifi, wifi, null, "wlan0", false))
    }

    @Test fun restorationOnSameNetworkIsPhysicalChangeNotValidationOnly() {
        assertTrue(NetworkTransitionPolicy.physicalChanged(wifi, wifi, "wlan0", "wlan0", true))
        assertFalse(NetworkTransitionPolicy.validationRegained(wifi, wifi, "wlan0", "wlan0", true, false, true))
    }

    @Test fun validationHintRequiresExactFalseToTrueOnUnchangedPhysicalNetwork() {
        for (before in listOf(null, false, true)) {
            for (after in listOf(null, false, true)) {
                assertEquals(before == false && after == true,
                    NetworkTransitionPolicy.validationRegained(wifi, wifi, "wlan0", "wlan0", false, before, after))
            }
        }
        assertFalse(NetworkTransitionPolicy.validationRegained(wifi, mobile, "wlan0", "wlan0", false, false, true))
        assertFalse(NetworkTransitionPolicy.validationRegained(wifi, wifi, "wlan0", "rmnet0", false, false, true))
    }

    @Test fun dnsOnlyChangeRemainsIndependentOfPhysicalIdentity() {
        val before = UpstreamDnsSnapshot(listOf("192.0.2.1", "192.0.2.2"), false, null)
        val after = before.copy(servers = before.servers.reversed())
        assertTrue(UpstreamDnsSnapshot.changed(before, after))
        assertFalse(NetworkTransitionPolicy.physicalChanged(wifi, wifi, "wlan0", "wlan0", false))
        assertFalse(NetworkTransitionPolicy.validationRegained(wifi, wifi, "wlan0", "wlan0", false, true, true))
    }
}
