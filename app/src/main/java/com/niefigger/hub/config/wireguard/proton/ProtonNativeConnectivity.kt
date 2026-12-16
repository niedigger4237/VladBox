package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.bg.proto.TestInstance
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.config.ConfigBean
import java.net.URI

/** Ephemeral test instance: no database writes, no running VPN replacement. */
internal object ProtonNativeConnectivity {
    suspend fun probe(config: String): Int {
        val url = DataStore.connectionTestURL
        val uri = URI(url)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() && uri.userInfo == null)
        val bean = ConfigBean().apply {
            initializeDefaultValues()
            type = 0
            name = "WARP connectivity probe"
            this.config = config
        }
        return TestInstance(ProxyEntity().putBean(bean), url, 10000).doTest()
    }
}
