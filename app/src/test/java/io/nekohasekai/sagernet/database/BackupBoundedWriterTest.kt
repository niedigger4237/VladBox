package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class BackupBoundedWriterTest {
    @Test fun refusesOverLimitBeforeWriting() {
        val output = StringWriter()
        val writer = BackupBoundedWriter(output, 5)
        writer.write("abc")
        writer.write("de")
        assertTrue(runCatching { writer.write("f") }.isFailure)
        assertEquals("abcde", output.toString())
        writer.close()
    }
}
