package com.niefigger.hub.fmt

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.fmt.wireguard.WireGuardBean
import com.niefigger.hub.proxy.anytls.AnyTLSBean
import org.junit.Assert.*
import org.junit.Test

class StandardLinkPolicyTest {
    private fun <T : AbstractBean> ready(bean: T): T = bean.apply {
        serverAddress = "example.org"; serverPort = 443; name = "Fixture"
        initializeDefaultValues()
    }

    private fun vless() = ready(VMessBean().apply {
        alterId = -1; uuid = "00000000-0000-4000-8000-000000000001"; security = "tls"
    })

    @Test fun ordinaryProfilesKeepStandardLinks() {
        val profiles = listOf(vless(), ready(HttpBean()), ready(SOCKSBean()),
            ready(ShadowsocksBean()), ready(TuicBean()), ready(HysteriaBean()),
            ready(NaiveBean()), ready(AnyTLSBean()))
        profiles.forEach { assertTrue(it.javaClass.simpleName, StandardLinkPolicy.supports(it)) }
        assertFalse(StandardLinkPolicy.supports(ready(WireGuardBean())))
    }

    @Test fun advancedVlessOptionsRequireSnLink() {
        val cases = listOf<(VMessBean) -> Unit>(
            { it.enableECH = true }, { it.enableMux = true; it.muxType = 3 },
            { it.tlsFragment = true }, { it.tlsClientKey = "fixture" },
            { it.tlsMinVersion = "1.2" }, { it.transportHeaders = "X-Test: value" },
            { it.outboundDialer = """{"tcp_fast_open":true}""" },
            { it.customOutboundJson = "{}" }, { it.grpcIdleTimeout = 10 }
        )
        cases.forEach { edit ->
            val bean = vless().apply(edit)
            assertFalse(StandardLinkPolicy.supports(bean))
            assertFalse(ProxyEntity().putBean(bean).haveStandardLink())
        }
    }

    @Test fun otherProtocolOptionsAreNotSilentlyDropped() {
        assertFalse(StandardLinkPolicy.supports(ready(HttpBean().apply { utlsFingerprint = "firefox" })))
        assertFalse(StandardLinkPolicy.supports(ready(SOCKSBean().apply { sUoT = true })))
        assertFalse(StandardLinkPolicy.supports(ready(ShadowsocksBean().apply { enableMux = true })))
        assertFalse(StandardLinkPolicy.supports(ready(TuicBean().apply { tuicIdleTimeout = "30s" })))
        assertFalse(StandardLinkPolicy.supports(ready(AnyTLSBean().apply { echConfig = "fixture" })))
        assertFalse(StandardLinkPolicy.supports(ready(HysteriaBean().apply { hy2BbrProfile = "aggressive" })))
        assertFalse(StandardLinkPolicy.supports(ready(NaiveBean().apply { sUoT = true })))
    }

    @Test fun compactExportUsesSnForNonPortableProfile() {
        val bean = vless().apply { enableMux = true; muxType = 3 }
        val entity = ProxyEntity().putBean(bean)
        assertTrue(entity.haveLink())
        assertFalse(entity.haveStandardLink())
        assertTrue(runCatching { entity.toStdLink() }.isFailure)
        val link = entity.toStdLink(compact = true)
        assertTrue(link.startsWith("sn://vmess?"))
        val restored = parseUniversal(link) as VMessBean
        assertTrue(restored.enableMux)
        assertEquals(3, restored.muxType.toInt())
        assertEquals(bean.uuid, restored.uuid)
        assertTrue(ProxyEntity().putBean(vless()).toStdLink(compact = true).startsWith("vless://"))
    }
}
