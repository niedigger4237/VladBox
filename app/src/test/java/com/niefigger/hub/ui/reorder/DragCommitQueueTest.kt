package com.niefigger.hub.ui.reorder

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DragCommitQueueTest {
    private data class Edit(val id: Long, val order: Long)

    @Test fun stageCoalescesStableIdsAndSubmitPublishesOnlyCommittedEdits() {
        val queue = DragCommitQueue<Edit>()
        assertFalse(queue.submit())
        queue.stage(7L, Edit(7L, 1L))
        queue.stage(3L, Edit(3L, 2L))
        queue.stage(7L, Edit(7L, 3L))
        assertTrue(queue.submit())
        queue.stage(7L, Edit(7L, 4L))
        val batches = mutableListOf<List<Edit>>()
        queue.drain { batches.add(it) }
        assertEquals(listOf(listOf(Edit(7L, 3L), Edit(3L, 2L))), batches)
        assertTrue(queue.submit())
        queue.drain { batches.add(it) }
        assertEquals(listOf(Edit(7L, 4L)), batches.last())
        assertFalse(queue.submit())
    }

    @Test fun concurrentCommitCannotAlterInFlightBatchAndUsesOneWorker() {
        val queue = DragCommitQueue<Edit>()
        queue.stage(7L, Edit(7L, 1L))
        assertTrue(queue.submit())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val batches = mutableListOf<List<Edit>>()
        try {
            val worker = executor.submit {
                queue.drain {
                    batches.add(it)
                    if (batches.size == 1) {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        assertEquals(listOf(Edit(7L, 1L)), it)
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            queue.stage(7L, Edit(7L, 2L))
            assertFalse(queue.submit())
            queue.stage(3L, Edit(3L, 3L))
            assertFalse(queue.submit())
            release.countDown()
            worker.get(5, TimeUnit.SECONDS)
            assertEquals(listOf(listOf(Edit(7L, 1L)), listOf(Edit(7L, 2L), Edit(3L, 3L))), batches)
            assertFalse(queue.submit())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun failedBatchIsRetainedAndNewerCommittedEditsWinOnRetry() {
        val queue = DragCommitQueue<Edit>()
        queue.stage(7L, Edit(7L, 1L))
        queue.stage(3L, Edit(3L, 2L))
        assertTrue(queue.submit())
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching {
            queue.drain {
                queue.stage(7L, Edit(7L, 4L))
                queue.stage(9L, Edit(9L, 5L))
                assertFalse(queue.submit())
                throw failure
            }
        }.exceptionOrNull())
        assertTrue(queue.submit())
        val batches = mutableListOf<List<Edit>>()
        queue.drain { batches.add(it) }
        assertEquals(listOf(listOf(Edit(7L, 4L), Edit(3L, 2L), Edit(9L, 5L))), batches)
        assertFalse(queue.submit())
    }

    @Test fun failedWriteCanBeRetriedWithoutNewEdits() {
        val queue = DragCommitQueue<Edit>()
        queue.stage(1L, Edit(1L, 2L))
        assertTrue(queue.submit())
        val failure = IllegalStateException("fixture")
        assertSame(failure, runCatching { queue.drain { throw failure } }.exceptionOrNull())
        assertTrue(queue.submit())
        queue.drain { assertEquals(listOf(Edit(1L, 2L)), it) }
        assertFalse(queue.submit())
    }
}
