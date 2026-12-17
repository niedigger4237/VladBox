package com.niefigger.hub.fmt

import com.niefigger.hub.BuildConfig
import com.niefigger.hub.SingBoxOptions.CustomSingBoxOption
import com.niefigger.hub.SingBoxOptions.Endpoint_WireGuardOptions
import com.niefigger.hub.fmt.config.ConfigBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.naive.buildNativeNaiveOutbound
import com.niefigger.hub.fmt.wireguard.WireGuardConf
import com.niefigger.hub.fmt.wireguard.buildSingBoxEndpointWireguardBean
import org.junit.Assert.*
import org.junit.Test

class ManagedProtocolOptionsTest {
    @Test fun customHopRemainsAnUnmodifiedCustomOption() {
        val bean = ConfigBean().apply {
            initializeDefaultValues()
            type = 1
            config = """{"type":"socks","server":"example.org","server_port":1080}"""
        }
        for (export in listOf(false, true)) {
            val option = buildManagedProtocolOptions(bean, export) as CustomSingBoxOption
            assertEquals(bean.config, option.config)
        }
    }

    @Test fun nativeMasqueCustomJsonRetainsOriginalFormatting() {
        val bean = ConfigBean().apply {
            initializeDefaultValues()
            type = 1
            config = """{
              "type": "masque",
              "address": "192.0.2.1",
              "port": 443,
              "credentials": {
                "private_key": "MAMCAQE=",
                "public_key": "MAMCAQI=",
                "ipv4": "192.0.2.2/32"
              },
              "tls": { "server_name": "example.com" }
            }"""
        }
        for (export in listOf(false, true)) {
            val option = buildManagedProtocolOptions(bean, export) as CustomSingBoxOption
            assertEquals(bean.config, option.config)
        }
    }

    @Test fun wireGuardAndAwgRetainEndpointAndRuntimeExportDifference() {
        val bean = WireGuardConf.parse("""
            [Interface]
            PrivateKey = test-private
            Address = 10.20.30.2/32
            Jc = 4
            Jmin = 40
            Jmax = 70
            [Peer]
            PublicKey = test-public
            Endpoint = example.org:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent())
        repeat(2) {
            for (export in listOf(false, true)) {
                val option = buildManagedProtocolOptions(bean, export)
                assertTrue(option is Endpoint_WireGuardOptions)
                assertEquals(buildSingBoxEndpointWireguardBean(bean, fastHandshakeRetry = !export).asMap(),
                    option.asMap())
            }
            bean.clearAmnezia()
        }
    }

    @Test fun naiveExportKeepsNativeOptionsButRuntimeRequiresCronetBuild() {
        val bean = NaiveBean().apply {
            initializeDefaultValues()
            serverAddress = "example.org"
            serverPort = 443
            proto = "https"
        }
        assertEquals(buildNativeNaiveOutbound(bean).asMap(), buildManagedProtocolOptions(bean, true).asMap())
        if (BuildConfig.NATIVE_NAIVE) {
            assertEquals(buildNativeNaiveOutbound(bean).asMap(), buildManagedProtocolOptions(bean, false).asMap())
        } else {
            val error = runCatching { buildManagedProtocolOptions(bean, false) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertEquals("NaiveProxy requires a Cronet-enabled build of NieFigger Hub", error!!.message)
        }
    }
}
