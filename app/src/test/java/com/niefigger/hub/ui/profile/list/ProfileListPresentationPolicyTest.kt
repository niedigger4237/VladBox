package com.niefigger.hub.ui.profile.list

import com.niefigger.hub.GroupOrder
import org.junit.Assert.*
import org.junit.Test

class ProfileListPresentationPolicyTest {
    private data class Row(
        val name: String, val type: String = "", val address: String = "",
        val status: Int = 0, val ping: Int = 0,
    )

    private fun filter(rows: Map<Long, Row>, query: String) =
        ProfileListPresentationPolicy.filteredIds(rows, query, Row::name, Row::type, Row::address)

    private fun sort(rows: List<Row>, order: Int) =
        ProfileListPresentationPolicy.sorted(rows, order, Row::name, Row::status, Row::ping)

    @Test fun searchMatchesNameProtocolAndAddressWithoutCaseSensitivity() {
        val rows = linkedMapOf(
            4L to Row("Москва"),
            2L to Row("other", "VLESS"),
            7L to Row("other", "WireGuard", "EDGE.Example.org"),
            9L to Row("unmatched"),
        )
        assertEquals(listOf(4L), filter(rows, "МОСК").toList())
        assertEquals(listOf(2L), filter(rows, "vLeSs").toList())
        assertEquals(listOf(7L), filter(rows, "edge.example").toList())
        assertTrue(filter(rows, "missing").isEmpty())
    }

    @Test fun searchPreservesMapIterationOrderAndDoesNotTrimQuery() {
        val rows = linkedMapOf(8L to Row("Alpha"), 1L to Row("alpha"), 5L to Row("Alpha beta"))
        assertEquals(listOf(8L, 1L, 5L), filter(rows, "ALPHA").toList())
        assertEquals(listOf(5L), filter(rows, "alpha ").toList())
        assertTrue(filter(rows, " alpha").isEmpty())
        assertEquals(listOf(8L, 1L, 5L), rows.keys.toList())
    }

    @Test fun matchingFieldsAreReadInShortCircuitOrder() {
        val calls = mutableListOf<String>()
        val rows = linkedMapOf(3L to Row("match"), 2L to Row("x", "match"), 1L to Row("y", "z", "match"))
        val ids = ProfileListPresentationPolicy.filteredIds(rows, "match",
            { calls.add("name:${it.name}"); it.name },
            { calls.add("type:${it.name}"); it.type },
            { calls.add("address:${it.name}"); it.address })
        assertEquals(listOf(3L, 2L, 1L), ids.toList())
        assertEquals(listOf("name:match", "name:x", "type:x", "name:y", "type:y", "address:y"), calls)
    }

    @Test fun originAndUnknownOrderReturnOriginalListWithoutReadingFields() {
        val rows = listOf(Row("Z"), Row("A"))
        for (order in listOf(GroupOrder.ORIGIN, -1)) {
            assertSame(rows, ProfileListPresentationPolicy.sorted(rows, order,
                { error("unexpected name") }, { error("unexpected status") }, { error("unexpected ping") }))
        }
    }

    @Test fun nameOrderUsesOriginalCaseSensitiveStableComparison() {
        val first = Row("A", "first")
        val second = Row("A", "second")
        val rows = listOf(Row("z"), first, Row("a"), second, Row("B"))
        assertEquals(listOf(first, second, rows[4], rows[2], rows[0]), sort(rows, GroupOrder.BY_NAME))
        assertEquals("z", rows.first().name)
    }

    @Test fun delayOrderRetainsLegacySentinelAndStableTies() {
        val failed = Row("failed", status = 2, ping = 1)
        val unknown = Row("unknown", ping = 0)
        val equal = Row("equal", status = 1, ping = 114514)
        val slow = Row("slow", status = 1, ping = 200000)
        val fast = Row("fast", status = 1, ping = 10)
        val rows = listOf(failed, slow, unknown, equal, fast)
        assertEquals(listOf(fast, failed, unknown, equal, slow), sort(rows, GroupOrder.BY_DELAY))
    }

    @Test fun delaySortNeverReadsPingOfUnsuccessfulRows() {
        val rows = listOf(Row("failed", status = 2), Row("ok", status = 1, ping = 20))
        assertEquals(listOf(rows[1], rows[0]), ProfileListPresentationPolicy.sorted(
            rows, GroupOrder.BY_DELAY, { error("unexpected name") }, Row::status,
            { check(it.status == 1); it.ping }
        ))
        assertTrue(sort(emptyList(), GroupOrder.BY_NAME).isEmpty())
        assertTrue(filter(emptyMap(), "query").isEmpty())
    }
}
