package com.niefigger.hub.bg

import org.junit.Assert.*
import org.junit.Test

class VpnNetworkRefreshPolicyTest {
    @Test fun diskScopeRotationOnlyForManagedOrdinaryVpnWithPersistentStorage() {
        for (config in listOf(false, true))
            for (raw in listOf(false, true))
                for (vpn in listOf(false, true))
                    for (storage in listOf(null, "memory", "persistent")) {
                        assertEquals(!config && !raw && vpn && storage == "persistent",
                            VpnNetworkRefreshPolicy.invalidateDiskScope(config, { raw }, vpn) { storage })
                    }
    }

    @Test fun persistentRequestRequiresManagedProfileAndPersistentStorage() {
        for (storage in listOf(null, "memory", "persistent"))
            for (raw in listOf(false, true))
                for (config in listOf(false, true)) {
                    assertEquals(storage == "persistent" && !raw && !config,
                        VpnNetworkRefreshPolicy.persistentCacheRequested(storage, { raw }, { config }))
                }
    }

    @Test fun refreshAdmissionRequiresEnabledNonpersistentNonrawWithoutExternalChains() {
        for (enabled in listOf(false, true))
            for (persistent in listOf(false, true))
                for (raw in listOf(false, true))
                    for (noChains in listOf(false, true)) {
                        assertEquals(enabled && !persistent && !raw && noChains,
                            VpnNetworkRefreshPolicy.canRefreshInPlace(enabled, persistent, { raw }, { noChains }))
                    }
    }

    @Test fun diskScopeChecksKeepOriginalReadOrderAndShortCircuit() {
        val reads = mutableListOf<String>()
        fun check(config: Boolean, raw: Boolean, vpn: Boolean) =
            VpnNetworkRefreshPolicy.invalidateDiskScope(config, { reads += "raw"; raw }, vpn) {
                reads += "storage"; "persistent"
            }
        assertFalse(check(true, false, true))
        assertTrue(reads.isEmpty())
        assertFalse(check(false, true, true))
        assertEquals(listOf("raw"), reads)
        reads.clear()
        assertFalse(check(false, false, false))
        assertEquals(listOf("raw"), reads)
        reads.clear()
        assertTrue(check(false, false, true))
        assertEquals(listOf("raw", "storage"), reads)
    }

    @Test fun persistentCheckDoesNotReadUnneededProfileFields() {
        assertFalse(VpnNetworkRefreshPolicy.persistentCacheRequested("memory", { error("raw read") }, { error("config read") }))
        assertFalse(VpnNetworkRefreshPolicy.persistentCacheRequested("persistent", { true }, { error("config read") }))
        val reads = mutableListOf<String>()
        assertTrue(VpnNetworkRefreshPolicy.persistentCacheRequested("persistent",
            { reads += "raw"; false }, { reads += "config"; false }))
        assertEquals(listOf("raw", "config"), reads)
    }

    @Test fun refreshDoesNotInspectExternalChainsWhenAlreadyRejected() {
        assertFalse(VpnNetworkRefreshPolicy.canRefreshInPlace(false, false, { error("raw read") }, { error("chain read") }))
        assertFalse(VpnNetworkRefreshPolicy.canRefreshInPlace(true, true, { error("raw read") }, { error("chain read") }))
        assertFalse(VpnNetworkRefreshPolicy.canRefreshInPlace(true, false, { true }, { error("chain read") }))
        val reads = mutableListOf<String>()
        assertTrue(VpnNetworkRefreshPolicy.canRefreshInPlace(true, false,
            { reads += "raw"; false }, { reads += "chains"; true }))
        assertEquals(listOf("raw", "chains"), reads)
    }
}
