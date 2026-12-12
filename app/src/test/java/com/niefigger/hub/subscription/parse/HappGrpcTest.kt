package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.importing.ProfileZip
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.v2ray.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class HappGrpcTest {
    private fun fixture() = XrayAutoSelectDefinitionTest().fixture()
    private fun JSONObject.grpc() = getJSONArray("outbounds").getJSONObject(1)
        .getJSONObject("streamSettings").getJSONObject("grpcSettings")

    @Test fun subscriptionAndBackup() = runBlocking {
        val bean = SubscriptionFormatParser.parseRaw(fixture().toString(),
            allowAutoSelectDefinitions = true)!!.single() as AutoSelectBean
        val copy = KryoConverters.deserializeBackup(AutoSelectBean(), KryoConverters.serialize(bean))
        val members = AutoSelectValidator.validate(copy).members.map { it.proxy as VMessBean }
        assertEquals(14, members.size)
        assertEquals(9, members.count { it.type == "tcp" })
        assertEquals(5, members.count { it.type == "grpc" })
        assertEquals(4, members.count { it.grpcAuthority == "example.net" })
        assertEquals("node10.example.org:443", members[9].grpcAuthority)
        assertEquals(13, members.count { it.utlsFingerprint == "firefox" })
        assertEquals("qq", members[9].utlsFingerprint)
    }

    @Test fun distinctAuthoritySurvivesOrdinaryImportAndExport() {
        val input = fixture()
        input.grpc().put("authority", "edge.invalid:8443").put("multiMode", false)
        val bean = XrayJsonImport.parse(input.getJSONArray("outbounds").getJSONObject(1)).single() as VMessBean
        val restored = XrayJsonImport.parse(XrayJsonExport.build(bean.clone(), XrayJsonExport.Format.MODERN)).single() as VMessBean
        assertEquals("edge.invalid:8443", restored.grpcAuthority)
        assertEquals("example.net", restored.sni)
        assertEquals("node2.example.org", restored.serverAddress)
    }

    @Test fun unsafeFieldsRejectTheEntireGroupWithoutValues() {
        for ((key, value) in listOf("authority" to "secret@host", "mode" to true, "multiMode" to true,
            "mode" to "false", "private-secret" to true)) {
            val input = fixture()
            input.grpc().put(key, value)
            val error = assertThrows(IllegalArgumentException::class.java) { XrayAutoSelectDefinition.prepare(input) }
            val field = if (key == "private-secret") "unknown" else key
            assertEquals("Auto Select validation stage=member index=2 transport=grpc field=$field", error.message)
            assertNull(error.cause)
        }
    }

    @Test fun zipCountsActualBytesAndSkipsEmptyEntries() {
        fun unpack(vararg entries: String): List<String> = runBlocking {
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                entries.forEachIndexed { index, text ->
                    zip.putNextEntry(ZipEntry("$index.json"))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
            val files = mutableListOf<String>()
            ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
                ProfileZip.read(zip, 8, 12) { _, text -> files.add(text) }
            }
            files
        }
        assertEquals(listOf("ok"), unpack("", "  ", "ok", ""))
        assertTrue(unpack("", "").isEmpty())
        assertEquals(listOf("12345678", "1234"), unpack("12345678", "1234"))
        assertThrows(IllegalArgumentException::class.java) { unpack(*Array(1025) { "" }) }
        assertThrows(IllegalArgumentException::class.java) { unpack("x".repeat(10000)) }
        assertThrows(IllegalArgumentException::class.java) { unpack("12345678", "12345") }
    }
}
