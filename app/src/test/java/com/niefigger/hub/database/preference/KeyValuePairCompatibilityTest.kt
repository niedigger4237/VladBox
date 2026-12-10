package com.niefigger.hub.database.preference

import com.niefigger.hub.database.BackupImportPlan
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

/** Independent byte fixtures for the persisted preference contract. */
@Suppress("DEPRECATION")
class KeyValuePairCompatibilityTest {
    @Test fun numericTagsAndBigEndianWidthsRemainCompatible() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), listOf(
            KeyValuePair.TYPE_UNINITIALIZED, KeyValuePair.TYPE_BOOLEAN,
            KeyValuePair.TYPE_FLOAT, KeyValuePair.TYPE_INT, KeyValuePair.TYPE_LONG,
            KeyValuePair.TYPE_STRING, KeyValuePair.TYPE_STRING_SET))
        val boolean = KeyValuePair("bool").put(true)
        assertArrayEquals(byteArrayOf(1), boolean.value)
        assertArrayEquals(byteArrayOf(0), KeyValuePair("bool").put(false).value)
        val float = KeyValuePair("float").put(1.25f)
        assertArrayEquals(byteArrayOf(0x3f, 0xa0.toByte(), 0, 0), float.value)
        val legacy = KeyValuePair("int").put(-2)
        assertEquals(3, legacy.valueType)
        assertArrayEquals(byteArrayOf(-1, -1, -1, -2), legacy.value)
        assertEquals(-2L, legacy.long!!)
        val long = KeyValuePair("long").put(0x0102030405060708L)
        assertEquals(4, long.valueType)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), long.value)
        assertEquals(0x0102030405060708L, long.long!!)
        for (row in listOf(boolean, float, legacy, long)) BackupImportPlan.validateSetting(row)
    }

    @Test fun unsetAndMismatchedTypesDoNotCoerceValues() {
        val unset = KeyValuePair("unset")
        assertEquals(0, unset.valueType)
        assertArrayEquals(byteArrayOf(), unset.value)
        assertNull(unset.boolean)
        assertNull(unset.float)
        assertNull(unset.long)
        assertNull(unset.string)
        assertNull(unset.stringSet)
        val text = KeyValuePair("text").put("123")
        assertNull(text.long)
        assertNull(text.boolean)
        val legacy = KeyValuePair("int").put(Int.MIN_VALUE)
        assertEquals(Int.MIN_VALUE.toLong(), legacy.long!!)
        assertNull(legacy.string)
        val modern = KeyValuePair("long").put(12L)
        assertNull(modern.int)
        BackupImportPlan.validateSetting(unset)
    }

    @Test fun unicodeScalarStringsUseUtf8WithoutLengthPrefix() {
        val row = KeyValuePair("text").put("Привет ✓")
        assertEquals(5, row.valueType)
        assertArrayEquals("Привет ✓".toByteArray(Charsets.UTF_8), row.value)
        assertEquals("Привет ✓", row.string)
        assertEquals("", KeyValuePair("empty").put("").string)
        BackupImportPlan.validateSetting(row)
    }

    @Test fun asciiStringSetsPreserveExistingByteLayoutAndEmptyEntries() {
        val row = KeyValuePair("set").put(linkedSetOf("a", "", "bc"))
        val fixture = byteArrayOf(0, 0, 0, 1, 97, 0, 0, 0, 0, 0, 0, 0, 2, 98, 99)
        assertEquals(6, row.valueType)
        assertArrayEquals(fixture, row.value)
        assertEquals(setOf("a", "", "bc"), row.stringSet)
        val empty = KeyValuePair("empty").put(emptySet<String>())
        assertArrayEquals(byteArrayOf(), empty.value)
        assertEquals(emptySet<String>(), empty.stringSet)
        BackupImportPlan.validateSetting(row)
        BackupImportPlan.validateSetting(empty)
    }

    @Test fun byteCountedUnicodeSetFixtureAlreadyDecodesAndValidates() {
        val entries = listOf("я", "漢字", "😀")
        val encoded = entries.map { it.toByteArray(Charsets.UTF_8) }
        val bytes = ByteBuffer.allocate(encoded.sumOf { 4 + it.size }).apply {
            for (entry in encoded) { putInt(entry.size); put(entry) }
        }.array()
        val row = KeyValuePair("set").apply {
            valueType = KeyValuePair.TYPE_STRING_SET
            value = bytes
        }
        assertEquals(entries.toSet(), row.stringSet)
        BackupImportPlan.validateSetting(row)
    }

    @Test fun unicodeStringSetWriterUsesByteLengthAndPreservesExistingReaderContract() {
        val entries = linkedSetOf("я", "", "漢字", "😀", "ascii")
        val row = KeyValuePair("set").put(entries)
        val expected = byteArrayOf(
            0, 0, 0, 2, 0xd1.toByte(), 0x8f.toByte(),
            0, 0, 0, 0,
            0, 0, 0, 6, 0xe6.toByte(), 0xbc.toByte(), 0xa2.toByte(),
            0xe5.toByte(), 0xad.toByte(), 0x97.toByte(),
            0, 0, 0, 4, 0xf0.toByte(), 0x9f.toByte(), 0x98.toByte(), 0x80.toByte(),
            0, 0, 0, 5, 97, 115, 99, 105, 105
        )
        assertEquals(KeyValuePair.TYPE_STRING_SET, row.valueType)
        assertArrayEquals(expected, row.value)
        assertEquals(entries, row.stringSet)
        BackupImportPlan.validateSetting(row)
    }

    @Test fun malformedLegacyCharacterCountFixtureIsRejectedBeforeBackupWrites() {
        // Historical writer used one UTF-16 code unit for this two-byte UTF-8 character.
        // Test the known malformed historical record, not a record written by the corrected writer.
        val row = KeyValuePair("set").apply {
            valueType = KeyValuePair.TYPE_STRING_SET
            value = byteArrayOf(0, 0, 0, 1, 0xd1.toByte(), 0x8f.toByte())
        }
        assertTrue(runCatching { BackupImportPlan.validateSetting(row) }.isFailure)
        assertTrue(runCatching { row.stringSet }.isFailure)
    }

    @Test fun backupRejectsMalformedWidthsTagsAndBlankKeys() {
        val invalid = listOf(
            KeyValuePair("unset").apply { value = byteArrayOf(1) },
            KeyValuePair("bool").put(true).apply { value = byteArrayOf(2) },
            KeyValuePair("float").put(1f).apply { value = byteArrayOf(0) },
            KeyValuePair("int").put(1).apply { value = byteArrayOf(0) },
            KeyValuePair("long").put(1L).apply { value = byteArrayOf(0) },
            KeyValuePair("unknown").apply { valueType = 99 },
            KeyValuePair("").put("value"),
            KeyValuePair("set").apply { valueType = 6; value = byteArrayOf(-1, -1, -1, -1) }
        )
        for (row in invalid) assertTrue("key=${row.key}",
            runCatching { BackupImportPlan.validateSetting(row) }.isFailure)
    }
}
