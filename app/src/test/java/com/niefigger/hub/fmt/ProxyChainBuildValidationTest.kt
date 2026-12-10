package com.niefigger.hub.fmt

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import org.junit.Assert.*
import org.junit.Test

class ProxyChainBuildValidationTest {
    private fun raw() = ProxyEntity(type = ProxyEntity.TYPE_CONFIG,
        configBean = ConfigBean().apply { initializeDefaultValues(); type = 0 })

    private fun wg(id: Long, port: Int = 0) = ProxyEntity(id = id, type = ProxyEntity.TYPE_WG,
        wgBean = WireGuardBean().apply { initializeDefaultValues(); wgListenPort = port })

    @Test fun legacyRejectionPrecedesRawConfigRejection() {
        val legacy = ProxyEntity(type = ProxyEntity.TYPE_NEKO)
        val error = runCatching { validateBuildChain(listOf(raw(), legacy)) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(ProxyEntity.LEGACY_NEKO_UNSUPPORTED, error!!.message)
        assertEquals("Full sing-box configurations cannot be used as individual chain hops",
            runCatching { validateBuildChain(listOf(raw())) }.exceptionOrNull()?.message)
    }

    @Test fun externalHysteriaCannotBePlacedBehindAnotherHop() {
        val external = ProxyEntity(type = ProxyEntity.TYPE_HYSTERIA,
            hysteriaBean = HysteriaBean().apply {
                initializeDefaultValues()
                protocolVersion = 1
                protocol = HysteriaBean.PROTOCOL_FAKETCP
            })
        assertTrue(external.needExternal())
        val error = runCatching { validateBuildChain(listOf(external, wg(1))) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.startsWith("External "))
        assertTrue(error.message!!.endsWith("cannot be safely routed through a preceding proxy"))
        validateBuildChain(listOf(wg(1), external))
    }

    @Test fun fixedWireGuardListenPortUsesPhysicalNotDialOrder() {
        val fixed = wg(1, 51820)
        val automatic = wg(2)
        validateBuildChain(listOf(automatic, fixed))
        val error = runCatching { validateBuildChain(listOf(fixed, automatic)) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.contains("Listen port 51820"))
    }
}
