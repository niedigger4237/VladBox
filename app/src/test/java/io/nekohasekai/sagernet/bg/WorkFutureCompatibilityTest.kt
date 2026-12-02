package io.nekohasekai.sagernet.bg

import androidx.work.Operation
import androidx.work.impl.utils.futures.SettableFuture
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/** Exercise WorkManager's actual future implementation on the app test classpath. */
class WorkFutureCompatibilityTest {
    @Test fun workFutureCompletesAndNotifiesListener() {
        val workFuture = SettableFuture.create<String>()
        val future: ListenableFuture<String> = workFuture
        var notified = false
        future.addListener(Runnable { notified = true }, Executor { it.run() })
        assertFalse(future.isDone)
        assertFalse(notified)
        assertTrue(workFuture.set("completed"))
        assertTrue(notified)
        assertEquals("completed", future.get())
        assertEquals(ListenableFuture::class.java, Operation::class.java.getMethod("getResult").returnType)
    }
}
