package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.trojan.TrojanBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfileEditorSessionTest {
    private fun row() = ProxyEntity(id = 7L, groupId = 2L, type = ProxyEntity.TYPE_SOCKS,
        socksBean = SOCKSBean().apply { initializeDefaultValues(); name = "original" })

    @Test fun sessionRetainsOriginalBaselineAndEditableRowWithoutReload() {
        val session = ProfileEditorSession(7L)
        val opened = row()
        assertSame(opened, session.resolve { assertEquals(7L, it); opened })
        session.markReady()
        opened.requireBean().name = "draft"
        assertTrue(session.canRestore(7L, 7L))
        assertSame(opened, session.resolve { error("must not reload on recreation") })
        assertTrue(session.baseline!!.matches(row()))
        assertFalse(session.baseline!!.matches(opened))
    }

    @Test fun missingRowResolutionIsNotRetriedImplicitly() {
        val session = ProfileEditorSession(7L)
        assertNull(session.resolve { null })
        assertNull(session.resolve { error("must not reload missing row") })
        assertNull(session.baseline)
    }

    @Test fun restorationRequiresReadyMatchingSessionAndCache() {
        val session = ProfileEditorSession(7L)
        assertFalse(session.canRestore(7L, 7L))
        session.markReady()
        assertTrue(session.canRestore(7L, 7L))
        assertFalse(session.canRestore(8L, 7L))
        assertFalse(session.canRestore(7L, 8L))
        assertFalse(ProfileEditorSession(7L).canRestore(7L, 7L))
    }

    @Test fun newEditorRequiresRetainedReadySessionEvenWithZeroId() {
        assertFalse(ProfileEditorSession(0L).canRestore(0L, 0L))
        val session = ProfileEditorSession(0L)
        session.markReady()
        assertTrue(session.canRestore(0L, 0L))
    }

    @Test fun pendingOrCompletedMutationCannotBeRestoredAsEditable() = runBlocking {
        val session = ProfileEditorSession(7L)
        session.markReady()
        session.saveGate.run {
            assertFalse(session.canRestore(7L, 7L))
        }
        assertFalse(session.canRestore(7L, 7L))
    }

    @Test fun failedMutationReleasesRetainedSessionForRetry() = runBlocking {
        val session = ProfileEditorSession(7L)
        session.markReady()
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching { session.saveGate.run { throw failure } }.exceptionOrNull())
        assertTrue(session.canRestore(7L, 7L))
    }

    @Test fun retainedVlessIdentityKeepsTransportAndSecurityWithoutReload() {
        val bean = VMessBean().apply {
            initializeDefaultValues()
            alterId = -1
            type = "xhttp"
            security = "reality"
            xhttpMode = "auto"
            realityPubKey = "fixture"
        }
        val session = ProfileEditorSession(0L)
        session.v2RayBean = bean
        session.markReady()
        assertTrue(session.canRestore(0L, 0L))
        assertSame(bean, session.v2RayBean)
        assertTrue(session.v2RayBean!!.isVLESS)
        assertEquals("xhttp", session.v2RayBean!!.type)
        assertEquals("reality", session.v2RayBean!!.security)
        assertEquals("fixture", session.v2RayBean!!.realityPubKey)
    }

    @Test fun retainedVmessDoesNotBecomeVlessFromAnotherSession() {
        val vmess = VMessBean().apply { initializeDefaultValues(); alterId = 0 }
        val first = ProfileEditorSession(7L)
        first.v2RayBean = vmess
        first.markReady()
        val second = ProfileEditorSession(8L)
        second.v2RayBean = VMessBean().apply { initializeDefaultValues(); alterId = -1 }
        assertFalse(first.v2RayBean!!.isVLESS)
        assertTrue(second.v2RayBean!!.isVLESS)
        assertSame(vmess, first.v2RayBean)
    }

    @Test fun httpAndTrojanRemainTheirOriginalBeanTypes() {
        for (bean in listOf(HttpBean(), TrojanBean())) {
            val session = ProfileEditorSession(0L)
            session.v2RayBean = bean
            session.markReady()
            assertTrue(session.canRestore(0L, 0L))
            assertSame(bean, session.v2RayBean)
            assertEquals(bean.javaClass, session.v2RayBean!!.javaClass)
            assertFalse(session.v2RayBean!!.isVLESS)
        }
    }

    @Test fun newSessionNeverInheritsAnotherEditorsProtocolBean() {
        val session = ProfileEditorSession(0L)
        session.v2RayBean = VMessBean().apply { alterId = -1 }
        session.markReady()
        val fresh = ProfileEditorSession(0L)
        assertNull(fresh.v2RayBean)
        assertFalse(fresh.canRestore(0L, 0L))
    }

}
