package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exercise the production exporter, not hand-written copies of its output.
 * Xray's -test parses/builds configuration and exits without starting a tunnel.
 * Keys below are public RFC 7748 test-vector material, not real account keys. */
class XrayCoreExportIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    private val uuid = "00000000-0000-4000-8000-000000000001"
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val privateBytes = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
    private val publicBytes = hex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
    private val realityKey = Base64.getUrlEncoder().withoutPadding().encodeToString(publicBytes)

    private fun ready(name: String, bean: AbstractBean): Pair<String, AbstractBean> {
        bean.name = name
        bean.serverAddress = "example.org"
        bean.serverPort = 443
        bean.initializeDefaultValues()
        return name to bean
    }

    private fun vless(transport: String, reality: Boolean = false) = VMessBean().apply {
        alterId = -1
        uuid = this@XrayCoreExportIntegrationTest.uuid
        type = transport
        security = "tls"
        sni = "example.org"
        if (reality) {
            realityPubKey = realityKey
            realityShortId = "abcd"
            utlsFingerprint = "chrome"
        }
        if (transport == "xhttp") {
            path = "/xhttp"
            xhttpMode = "stream-one"
            xhttpExtra = """{"x_padding_bytes":"100-1000"}"""
        }
        if (transport == "ws" || transport == "httpupgrade") path = "/proxy"
        if (transport == "grpc") path = "service"
    }

    private fun commonProfiles() = listOf(
        ready("vless-tcp-tls", vless("tcp")),
        ready("vless-tcp-reality", vless("tcp", true).apply { encryption = "xtls-rprx-vision" }),
        ready("vless-xhttp-reality", vless("xhttp", true)),
        ready("vless-xhttp-tls", vless("xhttp")),
        ready("vless-ws", vless("ws")),
        ready("vless-grpc", vless("grpc")),
        ready("vless-httpupgrade", vless("httpupgrade")),
        ready("vmess-ws", VMessBean().apply {
            alterId = 0; uuid = this@XrayCoreExportIntegrationTest.uuid
            type = "ws"; path = "/vmess"; security = "tls"; sni = "example.org"
        }),
        ready("trojan-grpc", TrojanBean().apply {
            password = "fixture-password"; type = "grpc"; path = "service"; security = "tls"; sni = "example.org"
        }),
        ready("shadowsocks", ShadowsocksBean().apply {
            method = "aes-256-gcm"; password = "fixture-password"
        }),
        ready("socks5", SOCKSBean().apply { username = "fixture"; password = "fixture-password" }),
        ready("https", HttpBean().apply {
            security = "tls"; sni = "example.org"; username = "fixture"; password = "fixture-password"
        }),
        ready("wireguard", WireGuardBean().apply {
            privateKey = Base64.getEncoder().encodeToString(privateBytes)
            peerPublicKey = Base64.getEncoder().encodeToString(publicBytes)
            localAddress = "10.0.0.2/32"
            reserved = "1,2,3"
        })
    )

    private fun modernOnlyProfiles() = listOf(
        ready("hysteria2", HysteriaBean().apply {
            protocolVersion = 2; serverPorts = "443"; authPayload = "fixture-password"; sni = "example.org"
        }),
        ready("hysteria2-salamander", HysteriaBean().apply {
            protocolVersion = 2; serverPorts = "443"; authPayload = "fixture-password"; sni = "example.org"
            obfuscation = "fixture-mask"; hy2ObfsType = "salamander"
        })
    )

    private fun validate(format: XrayJsonExport.Format, env: String, profiles: List<Pair<String, AbstractBean>>) {
        val binary = System.getenv(env)
        val required = System.getenv("XRAY_EXPORT_CHECK_REQUIRED") == "1"
        if (!required) assumeTrue("Set $env to enable external Xray validation", !binary.isNullOrBlank())
        assertFalse("Missing required $env", binary.isNullOrBlank())
        val executable = File(requireNotNull(binary))
        assertTrue("$env must point to an executable", executable.isFile && executable.canExecute())
        val failures = mutableListOf<String>()
        for ((name, bean) in profiles) {
            try {
                val config = temp.newFile("$name.json")
                config.writeText(XrayJsonExport.export(bean, format).first)
                val log = temp.newFile("$name.log")
                val process = ProcessBuilder(executable.absolutePath, "run", "-test", "-config", config.absolutePath)
                    .redirectErrorStream(true).redirectOutput(log).start()
                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(5, TimeUnit.SECONDS)
                    failures.add("$name: Xray validation timed out")
                } else if (process.exitValue() != 0) {
                    failures.add("$name: exit ${process.exitValue()}\n${log.readText()}")
                }
            } catch (e: Exception) {
                failures.add("$name: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        assertTrue("${format.name} Xray export validation failed:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test fun modernExportsAcceptedByXray() =
        validate(XrayJsonExport.Format.MODERN, "XRAY_MODERN_BIN", commonProfiles() + modernOnlyProfiles())

    @Test fun legacyExportsAcceptedByXray() =
        validate(XrayJsonExport.Format.LEGACY, "XRAY_LEGACY_BIN", commonProfiles())
}
