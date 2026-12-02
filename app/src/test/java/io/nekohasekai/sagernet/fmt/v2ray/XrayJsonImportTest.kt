package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayJsonImportTest {
    private val id = "00000000-0000-4000-8000-000000000001"

    @Test fun flatRealityXhttp() {
        val json = JSONObject("""{"outbounds":[{"tag":"proxy","protocol":"vless","settings":{"address":"example.org","port":443,"id":"$id","encryption":"none"},"streamSettings":{"network":"xhttp","security":"reality","realitySettings":{"serverName":"example.net","fingerprint":"firefox","password":"test-key","shortId":"abcd"},"xhttpSettings":{"path":"/test","mode":"auto","extra":{"xmux":{"maxConcurrency":"8-16"}}}}},{"protocol":"freedom","tag":"direct"}]}""")
        assertTrue(XrayJsonImport.recognizes(json))
        val b = XrayJsonImport.parse(json).single() as VMessBean
        assertEquals(-1, b.alterId.toInt())
        assertEquals(id, b.uuid)
        assertEquals("xhttp", b.type)
        assertEquals("test-key", b.realityPubKey)
        assertEquals("auto", b.effectiveRealityHybridMode())
        assertEquals("stream-one", XhttpExtra.resolveMode(b.xhttpMode, true, false))
        assertEquals("8-16", (XhttpExtra.toSingBox(b.xhttpExtra, b.xhttpMode, true)["xmux"] as Map<*, *>)["max_concurrency"])
    }

    @Test fun legacyVmessAndTrojan() {
        val vmess = JSONObject("""{"protocol":"vmess","settings":{"vnext":[{"address":"example.org","port":443,"users":[{"id":"$id","security":"auto","alterId":0}]}]},"streamSettings":{"network":"ws","security":"tls","tlsSettings":{"serverName":"example.net","alpn":["h2","http/1.1"]},"wsSettings":{"path":"/ws","headers":{"Host":"example.net","X-Test":"yes"}}}}""")
        val b = XrayJsonImport.parse(vmess).single() as VMessBean
        assertEquals("example.net", b.host)
        assertEquals("X-Test: yes", b.transportHeaders)
        assertEquals("h2,http/1.1", b.alpn)
        val t = XrayJsonImport.parse(JSONObject("""{"protocol":"trojan","settings":{"servers":[{"address":"example.org","port":443,"password":"test"}]},"streamSettings":{"security":"tls"}}""")).single() as TrojanBean
        assertEquals("test", t.password)
    }

    private fun accountConfig(protocol: String, account: JSONObject, legacy: Boolean): JSONObject {
        val server = JSONObject().put("address", "example.org").put("port", 443)
        val settings = if (legacy && protocol != "trojan") {
            server.put("users", org.json.JSONArray().put(account))
            JSONObject().put("vnext", org.json.JSONArray().put(server))
        } else {
            for (key in account.keys()) server.put(key, account.get(key))
            if (legacy) JSONObject().put("servers", org.json.JSONArray().put(server)) else server
        }
        return JSONObject().put("protocol", protocol).put("settings", settings)
    }

    @Test fun accountFieldsArePreservedInBothLayouts() {
        for (legacy in listOf(false, true)) {
            val vless = XrayJsonImport.parse(accountConfig("vless",
                JSONObject().put("id", id).put("flow", "xtls-rprx-vision").put("encryption", "none").put("alterId", 0), legacy)).single() as VMessBean
            assertEquals(id, vless.uuid)
            assertEquals(-1, vless.alterId.toInt())
            assertEquals("xtls-rprx-vision", vless.encryption)
            assertEquals("none", vless.vlessEncryption)
            val vmess = XrayJsonImport.parse(accountConfig("vmess",
                JSONObject().put("id", id).put("security", "aes-128-gcm").put("alterId", "0"), legacy)).single() as VMessBean
            assertEquals(id, vmess.uuid)
            assertEquals(0, vmess.alterId.toInt())
            assertEquals("aes-128-gcm", vmess.encryption)
            val trojan = XrayJsonImport.parse(accountConfig("trojan",
                JSONObject().put("password", "fixture"), legacy)).single() as TrojanBean
            assertEquals("fixture", trojan.password)
        }
    }

    @Test fun rejectsCrossProtocolAccountFields() {
        val invalid = listOf(
            "vless" to JSONObject().put("id", id).put("password", "unexpected"),
            "vless" to JSONObject().put("id", id).put("security", "auto"),
            "vmess" to JSONObject().put("id", id).put("flow", "xtls-rprx-vision"),
            "vmess" to JSONObject().put("id", id).put("encryption", "none"),
            "trojan" to JSONObject().put("password", "fixture").put("id", id),
            "trojan" to JSONObject().put("password", "fixture").put("alterId", 1)
        )
        for (legacy in listOf(false, true)) for ((protocol, account) in invalid) {
            assertTrue("$protocol legacy=$legacy", runCatching { XrayJsonImport.parse(accountConfig(protocol, account, legacy)) }.isFailure)
        }
    }

    @Test fun rejectsMalformedAccountValuesAndLossyFlow() {
        val invalid = listOf(
            "vless" to JSONObject().put("id", 123),
            "vless" to JSONObject().put("id", id).put("flow", "xtls-rprx-vision-udp443"),
            "vless" to JSONObject().put("id", id).put("encryption", true),
            "vless" to JSONObject().put("id", id).put("alterId", 1),
            "vmess" to JSONObject().put("id", id).put("alterId", "invalid"),
            "vmess" to JSONObject().put("id", id).put("alterId", 0.5),
            "vmess" to JSONObject().put("id", id).put("alterId", -1),
            "vmess" to JSONObject().put("id", id).put("security", JSONObject()),
            "trojan" to JSONObject().put("password", true)
        )
        for (legacy in listOf(false, true)) for ((protocol, account) in invalid) {
            assertTrue("$protocol legacy=$legacy", runCatching { XrayJsonImport.parse(accountConfig(protocol, account, legacy)) }.isFailure)
        }
    }

    private fun withTransport(stream: String): VMessBean {
        return XrayJsonImport.parse(accountConfig("vless", JSONObject().put("id", id), false)
            .put("streamSettings", JSONObject(stream))).single() as VMessBean
    }

    @Test fun acceptsUnambiguousXhttpEnvelopes() {
        for (settings in listOf(
            """{"host":"cdn.example.org","path":"/up","xPaddingBytes":"100-200"}""",
            """{"host":"cdn.example.org","path":"/up","extra":{"xPaddingBytes":"100-200"}}"""
        )) {
            val bean = withTransport("""{"network":"xhttp","xhttpSettings":$settings}""")
            assertEquals("cdn.example.org", bean.host)
            assertEquals("/up", bean.path)
            assertEquals("100-200", XhttpExtra.toSingBox(bean.xhttpExtra)["x_padding_bytes"])
        }
        val legacy = withTransport("""{"network":"splithttp","splithttpSettings":{"path":"/legacy"}}""")
        assertEquals("xhttp", legacy.type)
        assertEquals("/legacy", legacy.path)
    }

    @Test fun rejectsAmbiguousTransportAndXhttpOptions() {
        val streams = listOf(
            """{"network":"ws","method":"grpc"}""",
            """{"network":"raw","rawSettings":{},"tcpSettings":{}}""",
            """{"network":"xhttp","xhttpSettings":{},"splithttpSettings":{}}""",
            """{"network":"xhttp","xhttpSettings":{"xPaddingBytes":"100-200","extra":{"noGRPCHeader":true}}}""",
            """{"network":"xhttp","xhttpSettings":{"path":"/up","extra":{"path":"/other"}}}""",
            """{"network":"xhttp","xhttpSettings":{"extra":{"downloadSettings":{"address":"cdn.example.org","port":443,"xhttpSettings":{"xPaddingBytes":"100-200","extra":{"noGRPCHeader":true}}}}}}""",
            """{"network":"xhttp","xhttpSettings":{"extra":{"downloadSettings":{"address":"cdn.example.org","port":443,"xhttpSettings":{},"splithttpSettings":{}}}}}""",
            """{"network":"raw","rawSettings":{"header":{"type":"none","request":{"path":["/ignored"]}}}}"""
        )
        for (stream in streams) assertTrue(stream, runCatching { withTransport(stream) }.isFailure)
    }

    @Test fun validatesHttpHeadersAndEarlyDataPaths() {
        val ws = withTransport("""{"network":"ws","wsSettings":{"host":"cdn.example.org","path":"/ws","headers":{"Host":"cdn.example.org","X-Test":"yes"}}}""")
        assertEquals("cdn.example.org", ws.host)
        assertEquals("X-Test: yes", ws.transportHeaders)
        assertEquals("/upgrade?token=ed=value", withTransport("""{"network":"httpupgrade","httpupgradeSettings":{"path":"/upgrade?token=ed=value"}}""").path)
        for (stream in listOf(
            """{"network":"ws","wsSettings":{"host":"one.example.org","headers":{"Host":"two.example.org"}}}""",
            """{"network":"ws","wsSettings":{"headers":{"X-Test":"one","x-test":"two"}}}""",
            """{"network":"ws","wsSettings":{"path":"/ws?token=x&ed=2048"}}""",
            """{"network":"httpupgrade","httpupgradeSettings":{"path":"/up?ed=2048"}}"""
        )) assertTrue(stream, runCatching { withTransport(stream) }.isFailure)
    }

    @Test fun validatesGrpcAndKcpValues() {
        val grpc = withTransport("""{"network":"grpc","grpcSettings":{"serviceName":"service","idle_timeout":30,"health_check_timeout":15,"permit_without_stream":true}}""")
        assertEquals("service", grpc.path)
        assertEquals(30, grpc.grpcIdleTimeout.toInt())
        assertEquals(15, grpc.grpcPingTimeout.toInt())
        assertTrue(grpc.grpcPermitWithoutStream)
        val kcp = withTransport("""{"network":"mkcp","kcpSettings":{"mtu":1350,"tti":20,"uplinkCapacity":5,"downlinkCapacity":20,"readBufferSize":2,"writeBufferSize":2,"congestion":true,"header":{"type":"none"},"seed":"fixture"}}""")
        assertEquals("kcp", kcp.type)
        assertEquals("1350", kcp.kcpMtu)
        assertEquals("20", kcp.kcpTti)
        assertEquals("5", kcp.kcpUp)
        assertEquals("20", kcp.kcpDown)
        assertEquals("2", kcp.kcpRead)
        assertEquals("2", kcp.kcpWrite)
        assertTrue(kcp.kcpCongestion)
        assertEquals("none", kcp.kcpHeader)
        assertEquals("fixture", kcp.kcpSeed)
        for (stream in listOf(
            """{"network":"grpc","grpcSettings":{"idle_timeout":-1}}""",
            """{"network":"grpc","grpcSettings":{"health_check_timeout":1.5}}""",
            """{"network":"grpc","grpcSettings":{"multiMode":"true"}}""",
            """{"network":"kcp","kcpSettings":{"mtu":0}}""",
            """{"network":"kcp","kcpSettings":{"tti":"invalid"}}""",
            """{"network":"kcp","kcpSettings":{"readBufferSize":4294967296}}"""
        )) assertTrue(stream, runCatching { withTransport(stream) }.isFailure)
    }

    @Test fun tlsSettingsAndVersionsArePreserved() {
        val b = withTransport("""{"security":"tls","tlsSettings":{"serverName":"example.net","fingerprint":"firefox","allowInsecure":false,"disableSNI":true,"alpn":["h2","http/1.1"],"minVersion":"1.2","maxVersion":"1.3","curvePreferences":["X25519"],"cipherSuites":"TLS_AES_128_GCM_SHA256:TLS_AES_256_GCM_SHA384"}}""")
        assertEquals("firefox", b.utlsFingerprint)
        assertEquals("example.net", b.sni)
        assertTrue(b.tlsDisableSni)
        assertFalse(b.allowInsecure)
        assertEquals("h2,http/1.1", b.alpn)
        assertEquals("1.2", b.tlsMinVersion)
        assertEquals("1.3", b.tlsMaxVersion)
        assertEquals("X25519", b.tlsCurves)
        assertEquals("TLS_AES_128_GCM_SHA256,TLS_AES_256_GCM_SHA384", b.tlsCipherSuites)
    }

    @Test fun realityAliasesAndHybridModesArePreserved() {
        val key = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(1952))
        for ((option, mode) in listOf("" to "auto", ""","supportX25519MLKEM768":true""" to "enabled", ""","support_x25519mlkem768":false""" to "disabled")) {
            val b = withTransport("""{"security":"reality","realitySettings":{"publicKey":"fixture","password":"fixture","shortId":"abcd","fingerprint":"firefox","pqv":"$key","mldsa65Verify":"$key"$option}}""")
            assertEquals("fixture", b.realityPubKey)
            assertEquals("abcd", b.realityShortId)
            assertEquals("firefox", b.utlsFingerprint)
            assertEquals(key, b.realityMldsa65Verify)
            assertEquals(mode, b.effectiveRealityHybridMode())
        }
    }

    @Test fun rejectsConflictingAndMalformedTlsSettings() {
        for (stream in listOf(
            """{"security":"none","tlsSettings":{"serverName":"example.net"}}""",
            """{"security":"tls","realitySettings":{"password":"fixture"}}""",
            """{"security":"reality","tlsSettings":{"allowInsecure":true},"realitySettings":{"password":"fixture"}}""",
            """{"security":"tls","tlsSettings":{"minVersion":"1.3","maxVersion":"1.2"}}""",
            """{"security":"tls","tlsSettings":{"allowInsecure":"true"}}""",
            """{"security":"tls","tlsSettings":{"alpn":[42]}}""",
            """{"security":"reality","realitySettings":{"password":"one","publicKey":"two"}}""",
            """{"security":"reality","realitySettings":{"password":"fixture","fingerprint":"none"}}""",
            """{"security":"reality","realitySettings":{"password":"fixture","supportX25519MLKEM768":true,"support_x25519mlkem768":false}}""",
            """{"security":"reality","realitySettings":{"password":"fixture","mldsa65Verify":"one","pqv":"two"}}"""
        )) assertTrue(stream, runCatching { withTransport(stream) }.isFailure)
    }

    @Test fun downloadUsesSameRealityAndTlsValidation() {
        fun download(security: String, options: String): Map<*, *> {
            val name = if (security == "reality") "realitySettings" else "tlsSettings"
            val b = withTransport("""{"network":"xhttp","xhttpSettings":{"extra":{"downloadSettings":{"address":"cdn.example.net","port":443,"security":"$security","$name":$options}}}}""")
            return (XhttpExtra.toSingBox(b.xhttpExtra)["download"] as Map<*, *>)["tls"] as Map<*, *>
        }
        val tls = download("tls", """{"alpn":"h2,http/1.1","disableSNI":true,"minVersion":"1.2"}""")
        assertEquals(listOf("h2", "http/1.1"), tls["alpn"])
        assertEquals(true, tls["disable_sni"])
        val reality = download("reality", """{"password":"fixture","support-x25519mlkem768":true}""")
        assertEquals("chrome", (reality["utls"] as Map<*, *>)["fingerprint"])
        assertEquals(true, (reality["reality"] as Map<*, *>)["require_x25519mlkem768"])
        for (options in listOf(
            """{"password":"one","publicKey":"two"}""",
            """{"password":"fixture","fingerprint":"none"}""",
            """{"password":"fixture","supportX25519MLKEM768":true,"support-x25519mlkem768":false}"""
        )) assertTrue(runCatching { download("reality", options) }.isFailure)
    }

    @Test fun refusesChainAndNonEquivalentMux() {
        val b = JSONObject("""{"protocol":"vless","settings":{"address":"example.org","port":443,"id":"$id","encryption":"none"},"proxySettings":{"tag":"hop"}}""")
        assertTrue(runCatching { XrayJsonImport.parse(b) }.isFailure)
        b.remove("proxySettings")
        b.put("mux", JSONObject().put("enabled", true))
        assertTrue(runCatching { XrayJsonImport.parse(b) }.isFailure)
    }

    private fun withSocket(socket: String): VMessBean {
        return XrayJsonImport.parse(JSONObject("""{"protocol":"vless","settings":{"address":"example.org","port":443,"id":"$id"},"streamSettings":{"sockopt":$socket}}""")).single() as VMessBean
    }

    @Test fun ignoresXraySocketDnsAndHappyEyeballs() {
        for (strategy in listOf("AsIs", "ForceIPv4", "UseIPv6v4", "future-strategy")) {
            val b = withSocket("""{"domainStrategy":"$strategy","happyEyeballs":{"prioritizeIPv6":true,"tryDelayMs":250,"interleave":2,"maxConcurrentTry":4}}""")
            assertEquals(0, JSONObject(b.outboundDialer.ifBlank { "{}" }).length())
        }
    }

    @Test fun retainsSupportedSocketOptions() {
        val b = withSocket("""{"domainStrategy":"ForceIPv4","happyEyeballs":{"tryDelayMs":250},"tcpFastOpen":true,"tcpKeepAliveIdle":30,"tcpKeepAliveInterval":10}""")
        val dialer = JSONObject(b.outboundDialer)
        assertEquals(3, dialer.length())
        assertTrue(dialer.getBoolean("tcp_fast_open"))
        assertEquals("30s", dialer.getString("tcp_keep_alive"))
        assertEquals("10s", dialer.getString("tcp_keep_alive_interval"))
    }

    @Test fun stillRejectsOtherUnsupportedSocketOptions() {
        assertTrue(runCatching { withSocket("""{"domainStrategy":"AsIs","customSockopt":[{"opt":"1"}]}""") }.isFailure)
    }

    @Test fun prefersExplicitProfileName() {
        val outbound = JSONObject("""{"protocol":"vless","tag":"proxy","remarks":"Swiss VPN","name":"Other","settings":{"address":"example.org","port":443,"id":"$id"}}""")
        assertEquals("Swiss VPN", XrayJsonImport.parse(outbound, "file.json").single().name)
        outbound.remove("remarks")
        assertEquals("Other", XrayJsonImport.parse(outbound, "file.json").single().name)
        outbound.remove("name")
        val full = JSONObject().put("remarks", "Config title").put("outbounds", org.json.JSONArray().put(outbound))
        assertEquals("Config title", XrayJsonImport.parse(full, "file.json").single().name)
    }

    @Test fun genericTagFallsBackToFilenameOrEndpoint() {
        val outbound = JSONObject("""{"protocol":"vless","tag":"proxy","settings":{"address":"example.org","port":443,"id":"$id"}}""")
        assertEquals("My VPN", XrayJsonImport.parse(outbound, "My VPN.JSON").single().name)
        assertEquals("VLESS — example.org", XrayJsonImport.parse(outbound).single().name)
        outbound.put("tag", "Zurich")
        assertEquals("Zurich", XrayJsonImport.parse(outbound).single().name)
    }

    @Test fun nativeSingBoxNotMisidentified() {
        assertFalse(XrayJsonImport.recognizes(JSONObject("""{"outbounds":[{"type":"vless","server":"example.org","server_port":443}]}""")))
    }
    @Test fun legacyNativeJsonIsNotXray() {
        assertFalse(XrayJsonImport.recognizes(JSONObject("""{"server":"example.org:443","protocol":"faketcp","up_mbps":20}""")))
        assertFalse(XrayJsonImport.recognizes(JSONObject("""{"remote_addr":"example.org","protocol":"trojan"}""")))
    }
}
