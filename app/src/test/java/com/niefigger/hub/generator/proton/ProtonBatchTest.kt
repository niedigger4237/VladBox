package com.niefigger.hub.generator.proton

import com.niefigger.hub.config.wireguard.proton.ProtonParser
import com.niefigger.hub.config.wireguard.proton.ProtonNetwork
import com.niefigger.hub.config.wireguard.ProtonStructuredExporter
import org.junit.Assert.*
import org.junit.Test
import org.bouncycastle.util.encoders.Base64
import com.niefigger.hub.config.wireguard.ProtonConfExporter as Conf

class ProtonBatchTest {
    private val key = Base64.toBase64String(ByteArray(32) { 7 })
    private val options = Conf.Options(defaultI1 = "<b 0x01020304>")
    private fun source(name: String, endpoint: String = "192.0.2.1:51820",
                       addresses: String = "10.2.0.2/32", extensions: String = "") =
        ProtonParser.Source(name, """
            [Interface]
            PrivateKey = $key
            Address = $addresses
            $extensions
            [Peer]
            PublicKey = $key
            DNSPlaceholder = ignored
            AllowedIPs = 0.0.0.0/0
            Endpoint = $endpoint
        """.trimIndent())

    @Test fun invalidInputsDoNotPreventValidExports() {
        for (format in Conf.Format.entries) {
            val batch = ProtonStructuredExporter.convert(listOf(
                source("broken.conf").copy(text = "[Interface]"),
                source("valid.conf")
            ), options.copy(format = format))
            assertEquals(1, batch.outputs.size)
            assertEquals(1, batch.errors.size)
            assertTrue(batch.errors.single().startsWith("broken.conf:"))
            assertFalse(batch.errors.single().contains(key))
        }
    }

    @Test fun clashSkipsOnlyProfilesThatCannotBeRendered() {
        val batch = ProtonStructuredExporter.convert(listOf(
            source("first.conf"),
            source("bad.conf", "192.0.2.2:51820", "10.2.0.2/32, 10.2.0.3/32"),
            source("last.conf", "192.0.2.3:51820")
        ), options.copy(format = Conf.Format.CLASH))
        assertEquals(1, batch.outputs.size)
        assertEquals(1, batch.errors.size)
        assertTrue(batch.errors.single().startsWith("bad.conf:"))
        val yaml = batch.outputs.single().text
        assertTrue(yaml.contains("server: \"192.0.2.1\""))
        assertTrue(yaml.contains("server: \"192.0.2.3\""))
        assertFalse(yaml.contains("192.0.2.2"))
        assertFalse(yaml.contains("\"bad\""))
    }

    @Test fun allInvalidClashProfilesProduceNoEmptyYaml() {
        val batch = ProtonStructuredExporter.convert(listOf(
            source("bad.conf", addresses = "10.2.0.2/32, 10.2.0.3/32")
        ), options.copy(format = Conf.Format.CLASH))
        assertTrue(batch.outputs.isEmpty())
        assertEquals(1, batch.errors.size)
    }

    @Test fun identicalParsedProfilesAreSkippedRegardlessOfNameAndComments() {
        val first = source("first.conf")
        val duplicate = first.copy(name = "another.conf", text = "# comment\r\n" +
            first.text.replace("\n", "\r\n"))
        val different = source("third.conf", "192.0.2.1:443")
        val batch = ProtonStructuredExporter.convert(listOf(first, duplicate, different), options)
        assertEquals(listOf("first.conf", "third.conf"), batch.outputs.map { it.fileName })
        assertEquals(1, batch.errors.size)
        assertTrue(batch.errors.single().contains("Duplicate configuration (skipped)"))
    }

    @Test fun filenameConflictsAreCaseInsensitiveButDistinctProfilesSurvive() {
        val batch = ProtonStructuredExporter.convert(listOf(
            source("Node.conf"),
            source("node.conf", "192.0.2.2:51820"),
            source("node_2.conf", "192.0.2.3:51820"),
            source("CON.conf", "192.0.2.4:51820"),
            source("LPT1.conf", "192.0.2.5:51820")
        ), options)
        assertTrue(batch.errors.isEmpty())
        assertEquals(listOf("Node.conf", "node_2.conf", "node_2_2.conf", "config_CON.conf", "config_LPT1.conf"),
            batch.outputs.map { it.fileName })
    }

    @Test fun clashNamesCannotCollideWithGroupsOrBuiltins() {
        val batch = ProtonStructuredExporter.convert(listOf(
            source("Other.conf"),
            source("other.conf", "192.0.2.2:51820"),
            source("DIRECT.conf", "192.0.2.3:51820"),
            source("Proton.conf", "192.0.2.4:51820")
        ), options.copy(format = Conf.Format.CLASH))
        assertTrue(batch.errors.isEmpty())
        val yaml = batch.outputs.single().text
        for (name in listOf("Other 2", "other 3", "DIRECT 2", "Proton 2")) {
            assertTrue(yaml.contains("- name: \"$name\""))
            assertTrue(yaml.contains("- \"$name\""))
        }
    }

    @Test fun longNamesAreBoundedAndCannotEscapeOutputFolder() {
        val batch = ProtonStructuredExporter.convert(listOf(
            source("../" + "a".repeat(1000) + ".conf"),
            source("..\\escape.conf", "192.0.2.2:51820")
        ), options)
        assertTrue(batch.errors.isEmpty())
        assertTrue(batch.outputs.all { it.fileName.length <= 130 })
        assertTrue(batch.outputs.all { it.fileName.matches(Regex("[A-Za-z0-9_]+\\.conf")) })
    }
    @Test fun repeatedRouteCalculationIsLocalAndIncludesDnsInKey() {
        var calls = 0
        val memo = ProtonNetwork.RouteMemo { routes, dns ->
            calls++
            ProtonNetwork.excludeLan(routes, dns)
        }
        val routes = listOf("0.0.0.0/0")
        val first = memo.resolve(routes, listOf("10.2.0.1"))
        assertSame(first, memo.resolve(routes.toList(), listOf("10.2.0.1")))
        assertEquals(1, calls)
        assertNotEquals(first, memo.resolve(routes, listOf("10.2.0.2")))
        assertEquals(2, calls)
        memo.resolve(routes, listOf("10.2.0.1"))
        assertEquals(3, calls)
    }

    @Test fun batchRouteReusePreservesExportText() {
        val sources = (1..10).map { source("node_$it.conf", "192.0.2.$it:51820") }
        val settings = options.copy(excludeLan = true)
        val batch = ProtonStructuredExporter.convert(sources, settings)
        assertTrue(batch.errors.isEmpty())
        assertEquals(sources.mapIndexed { index, src ->
            Conf.export(ProtonParser.parse(src), settings, index)
        }, batch.outputs)
    }

    @Test fun cancellationAbortsParsingAndRenderingForAllFormats() {
        val sources = (1..10).map { source("node_$it.conf", "192.0.2.$it:51820") }
        for (format in Conf.Format.entries) {
            for (stopAt in listOf(3, 14)) {
                var checks = 0
                assertThrows(java.util.concurrent.CancellationException::class.java) {
                    ProtonStructuredExporter.convert(sources, options.copy(format = format)) {
                        if (++checks == stopAt) throw java.util.concurrent.CancellationException()
                    }
                }
                assertEquals(stopAt, checks)
            }
        }
    }
}
