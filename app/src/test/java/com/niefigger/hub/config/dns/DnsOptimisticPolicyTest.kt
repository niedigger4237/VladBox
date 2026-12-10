package com.niefigger.hub.config.dns

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DnsOptimisticPolicyTest {
    @Test fun optInOnly() {
        assertNull(DnsOptimisticPolicy.options(false, "off"))
        assertNull(DnsOptimisticPolicy.options(false, "invalid"))
        assertNull(DnsOptimisticPolicy.options(true, "5m"))
    }

    @Test fun defaultInheritsCoreWindow() {
        assertEquals(true, DnsOptimisticPolicy.options(false, "default"))
        assertNull(DnsOptimisticPolicy.options(true, "default"))
    }

    @Test fun allSupportedWindows() {
        for (window in listOf("30s", "5m", "1h", "24h", "72h")) {
            assertEquals(mapOf("enabled" to true, "timeout" to window),
                DnsOptimisticPolicy.options(false, window))
        }
    }
}
