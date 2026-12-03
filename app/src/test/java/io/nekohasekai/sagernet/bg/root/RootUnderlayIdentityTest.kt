package io.nekohasekai.sagernet.bg.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootUnderlayIdentityTest {
    private val first = RootUnderlayState.Present(101L, "rmnet_data1")
    private val next = RootUnderlayState.Present(202L, "rmnet_data1")

    @Test fun detectsNewHandleOnSameInterface() {
        val identity = RootUnderlayIdentity()
        assertEquals(RootUnderlayIdentity.Change(null, first), identity.observe(first))
        assertNull(identity.observe(first))
        assertEquals(RootUnderlayIdentity.Change(first, next), identity.observe(next))
        assertNull(identity.observe(next))
    }

    @Test fun detectsInterfaceChangeWithSameHandle() {
        val identity = RootUnderlayIdentity()
        val wifi = first.copy(interfaceName = "wlan0")
        identity.observe(first)
        assertEquals(RootUnderlayIdentity.Change(first, wifi), identity.observe(wifi))
    }

    @Test fun unknownDoesNotEraseVerifiedBaseline() {
        val identity = RootUnderlayIdentity()
        assertNull(identity.observe(null))
        identity.observe(first)
        assertNull(identity.observe(null))
        assertNull(identity.observe(first))
        assertEquals(RootUnderlayIdentity.Change(first, next), identity.observe(next))
    }

    @Test fun absenceAndRecoveryAreDistinctEvenOnSameNetwork() {
        val identity = RootUnderlayIdentity()
        identity.observe(first)
        assertEquals(RootUnderlayIdentity.Change(first, RootUnderlayState.Absent),
            identity.observe(RootUnderlayState.Absent))
        assertNull(identity.observe(RootUnderlayState.Absent))
        assertNull(identity.observe(null))
        assertEquals(RootUnderlayIdentity.Change(RootUnderlayState.Absent, first),
            identity.observe(first))
    }

    @Test fun rescanOnlyOnVerifiedChangeOrReturn() {
        val identity = RootUnderlayIdentity()
        val a = RootUnderlayState.Present(101L, "rmnet_data1")
        val b = RootUnderlayState.Present(202L, "rmnet_data1")
        org.junit.Assert.assertFalse(identity.observe(a)!!.requestsRescan)
        org.junit.Assert.assertNull(identity.observe(a))
        org.junit.Assert.assertTrue(identity.observe(b)!!.requestsRescan)
        org.junit.Assert.assertFalse(identity.observe(RootUnderlayState.Absent)!!.requestsRescan)
        org.junit.Assert.assertTrue(identity.observe(b)!!.requestsRescan)
    }

    @Test fun sameInterfaceHintRequiresTwoVerifiedDifferentHandles() {
        val identity = RootUnderlayIdentity()
        val a = RootUnderlayState.Present(101L, "rmnet_data1")
        val b = RootUnderlayState.Present(202L, "rmnet_data1")
        assertNull(identity.observe(a)!!.sameInterfaceName)
        assertEquals("rmnet_data1", identity.observe(b)!!.sameInterfaceName)
        assertNull(identity.observe(b))
        assertNull(identity.observe(b.copy(interfaceName = "rmnet_data4"))!!.sameInterfaceName)
        assertNull(identity.observe(RootUnderlayState.Absent)!!.sameInterfaceName)
        assertNull(identity.observe(a)!!.sameInterfaceName)
    }
}
