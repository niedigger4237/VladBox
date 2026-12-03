package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.*
import org.junit.Test

class RootUnderlayAdmissionTest {
    private fun config(auto: String = "true", controller: String = "127.0.0.1:9090", secret: String = "test-secret") =
        """{"route":{"auto_detect_interface":$auto},"experimental":{"clash_api":{"external_controller":"$controller","secret":"$secret"}}}"""

    @Test fun requiresAuthenticatedLocalNativeMonitor() {
        assertTrue(RootUnderlayAdmission.generalRescan(config(), "test-secret"))
        assertFalse(RootUnderlayAdmission.generalRescan(config(auto = "false"), "test-secret"))
        assertFalse(RootUnderlayAdmission.generalRescan(config(auto = "\"true\""), "test-secret"))
        assertFalse(RootUnderlayAdmission.generalRescan(config(controller = "0.0.0.0:9090"), "test-secret"))
        assertFalse(RootUnderlayAdmission.generalRescan(config(controller = "127.0.0.1:9091"), "test-secret"))
        assertFalse(RootUnderlayAdmission.generalRescan(config(secret = "other"), "test-secret"))
        assertFalse(RootUnderlayAdmission.generalRescan(config(secret = ""), ""))
        assertFalse(RootUnderlayAdmission.generalRescan("{}", "test-secret"))
        assertFalse(RootUnderlayAdmission.generalRescan("invalid", "test-secret"))
    }

    @Test fun observerAdmissionPreservesWireGuardAndAvoidsDuplicateSenders() {
        for (wg in listOf(false, true)) for (general in listOf(false, true)) {
            val observation = RootUnderlayAdmission.Observation(wg, general)
            assertEquals(wg || general, observation.enabled)
            val change = RootUnderlayIdentity.Change(
                RootUnderlayState.Present(101L, "rmnet_data1"),
                RootUnderlayState.Present(202L, "rmnet_data1")
            )
            assertTrue(change.requestsRescan)
            assertEquals(if (wg) "rmnet_data1" else null, observation.sameInterfaceHint(change))
        }
    }
}
