package com.niefigger.hub.proxy.shadowtls

import com.niefigger.hub.fmt.v2ray.buildSingBoxOutboundTLS
import com.niefigger.hub.SingBoxOptions

fun buildSingBoxOutboundShadowTLSBean(bean: ShadowTLSBean): SingBoxOptions.Outbound_ShadowTLSOptions {
    return SingBoxOptions.Outbound_ShadowTLSOptions().apply {
        type = "shadowtls"
        com.niefigger.hub.fmt.v2ray.applyClientDialer(bean.outboundDialer, "", _hack_config_map)
        server = bean.serverAddress
        server_port = bean.serverPort
        version = bean.version
        password = bean.password
        tls = buildSingBoxOutboundTLS(bean)
    }
}
