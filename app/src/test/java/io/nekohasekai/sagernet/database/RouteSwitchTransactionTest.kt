package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test

class RouteSwitchTransactionTest {
    private data class State(val id: String, val routes: List<String>, val dns: String)
    private val old = State("default", listOf("ads", "ru"), "remote")
    private val next = State("other", listOf("direct"), "direct_only")

    @Test fun appliesActiveInputsBeforePublishingSelection() {
        var active = old
        var published = old
        RouteSwitchTransaction.apply(old, next, { active = it }, {
            assertEquals(next, active)
            published = it
        })
        assertEquals(next, active)
        assertEquals(next, published)
    }

    @Test fun failuresRestoreBothStoresEvenAfterPartialWrites() {
        for (phase in listOf("active", "publish")) {
            var active = old
            var published = old
            val failure = IllegalStateException(phase)
            val result = runCatching {
                RouteSwitchTransaction.apply(old, next, {
                    active = it
                    if (it == next && phase == "active") throw failure
                }, {
                    published = it
                    if (it == next && phase == "publish") throw failure
                })
            }
            assertSame(failure, result.exceptionOrNull())
            assertEquals(old, active)
            assertEquals(old, published)
        }
    }

    @Test fun rollbackFailureDoesNotHideOriginalOrSkipOtherCompensation() {
        val initial = IllegalStateException("publish")
        val rollback = IllegalStateException("active rollback")
        var published = old
        val error = runCatching {
            RouteSwitchTransaction.apply(old, next, {
                if (it == old) throw rollback
            }, {
                published = it
                if (it == next) throw initial
            })
        }.exceptionOrNull()
        assertSame(initial, error)
        assertEquals(listOf(rollback), error!!.suppressed.toList())
        assertEquals(old, published)
    }
}
