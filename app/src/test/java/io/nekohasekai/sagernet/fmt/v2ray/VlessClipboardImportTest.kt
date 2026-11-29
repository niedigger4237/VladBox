package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.group.RawUpdater
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VlessClipboardImportTest {
    private val prefix = "vless://00000000-0000-4000-8000-000000000001@example.org:443"

    @Test fun importsOrdinaryVlessUriInsteadOfEmptyJsonResult() = runBlocking {
        val bean = RawUpdater.parseRaw("$prefix?type=tcp&security=tls#Example")!!.single() as VMessBean
        assertTrue(bean.isVLESS)
        assertEquals("tcp", bean.type)
        assertEquals("Example", bean.name)
    }

    @Test fun importsXhttpRealityWithBomAndAliases() = runBlocking {
        val link = prefix.replace("vless://", "VLESS://") +
            "?type=splithttp&security=reality&pbk=test-key&sid=abcd&fp=firefox&host=cdn.example.org&path=%2Ftest&mode=stream-one&headerType=http#XHTTP"
        val bean = RawUpdater.parseRaw(" \uFEFF$link\n")!!.single() as VMessBean
        assertTrue(bean.isVLESS)
        assertEquals("xhttp", bean.type)
        assertEquals("stream-one", bean.xhttpMode)
        assertEquals("/test", bean.path)
        assertEquals("cdn.example.org", bean.host)
        assertEquals("test-key", bean.realityPubKey)
    }

    @Test fun invalidVlessIsNotReportedAsEmptyClipboard() = runBlocking {
        val result = runCatching { RawUpdater.parseRaw("vless://example.org:443?type=xhttp") }
        assertTrue(result.isFailure)
        assertEquals("Invalid VLESS user info", result.exceptionOrNull()?.message)
    }

    @Test fun rawTransportAliasPreservesTcp() {
        val bean = parseV2Ray("$prefix?type=raw&security=tls")
        assertEquals("tcp", bean.type)
    }
}
