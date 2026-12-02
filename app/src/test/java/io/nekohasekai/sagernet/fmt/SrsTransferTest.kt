package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException

class SrsTransferTest {
    @Test fun exactLimitSucceedsAndOversizeNeverWritesPastLimit() {
        val output = ByteArrayOutputStream()
        assertEquals(4L, SrsTransfer.copy(byteArrayOf(1, 2, 3, 4).inputStream(), output, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), output.toByteArray())
        val oversized = ByteArrayOutputStream()
        assertTrue(runCatching { SrsTransfer.copy(ByteArray(16000).inputStream(), oversized, 9000) }.isFailure)
        assertTrue(oversized.size() <= 9000)
        assertTrue(runCatching { SrsTransfer.copy(byteArrayOf().inputStream(), output, 4) }.isFailure)
    }

    @Test fun cancellationIsNotSwallowed() {
        val output = ByteArrayOutputStream()
        var checks = 0
        val result = runCatching {
            SrsTransfer.copy(ByteArray(16000).inputStream(), output) {
                if (++checks == 2) throw CancellationException("cancelled")
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(8192, output.size())
    }
}
