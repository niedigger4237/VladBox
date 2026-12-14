package com.niefigger.hub.subscription.parse

import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.DefinitionProblem
import com.niefigger.hub.ui.qr.QrImportPayload
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ProviderReviewTest {
    private fun document(n: Int): JSONObject {
        val doc = XrayAutoSelectDefinitionTest().fixture().put("remarks", "Group Ω")
        doc.remove("burstObservatory")
        val groups = JSONArray()
        val routes = JSONArray()
        repeat(n) { i ->
            val tag = "unit ${i * 11}"
            groups.put(JSONObject().put("tag", tag).put("selector", JSONArray().put(if (i == 1) "proxy-2" else "proxy"))
                .put("strategy", JSONObject().put("type", "random")))
            routes.put(JSONObject().put("balancerTag", tag))
        }
        return doc.put("routing", JSONObject().put("balancers", groups).put("rules", routes))
    }

    private fun JSONObject.strategy(i: Int) = getJSONObject("routing").getJSONArray("balancers")
        .getJSONObject(i).getJSONObject("strategy")

    @Test fun independentDocumentsAndSharedMembers() = runBlocking {
        for (n in listOf(1, 3, 5, 10)) {
            val doc = document(n)
            val json = JSONArray().put(doc).put(doc).put(doc.getJSONArray("outbounds").get(0)).toString()
            val parsed = QrImportPayload.parse(Base64.getEncoder().encodeToString(json.toByteArray())) { report ->
                assertTrue(report.complete)
                assertEquals(n * 2, report.compatible)
                assertEquals(3, report.documents)
                assertEquals(1, report.physical)
                assertEquals(14, report.rows.first().members)
                if (n > 1) assertEquals(1, report.rows[1].members)
                setOf(0, n)
            }
            assertEquals(3, parsed.beans.size)
            assertEquals(2, parsed.beans.filterIsInstance<AutoSelectBean>().size)
            assertNotSame(parsed.beans[0], parsed.beans[1])
        }
    }

    @Test fun partialRequiresExplicitCheckedSelection() = runBlocking {
        val doc = document(5)
        doc.strategy(1).put("type", "weightedRandom")
        doc.strategy(2).put("settings", JSONObject().put("weights", JSONArray().put(3)))
        doc.getJSONObject("routing").getJSONArray("balancers").getJSONObject(3).put("selector", JSONArray().put("missing"))
        val input = doc.toString()
        assertTrue(runCatching { QrImportPayload.parse(input) }.isFailure)
        for (selection in listOf(emptySet(), setOf(1), setOf(0, 2), setOf(35))) {
            assertTrue(runCatching { QrImportPayload.parse(input) { selection } }.isFailure)
        }
        val result = QrImportPayload.parse(input) { review ->
            assertEquals(2, review.compatible)
            assertEquals(3, review.incompatible)
            assertEquals(DefinitionProblem.UNSUPPORTED_STRATEGY, review.rows[1].reason)
            assertEquals(DefinitionProblem.UNSUPPORTED_STRATEGY_SETTINGS, review.rows[2].reason)
            assertEquals(ProviderReview.State.DEPENDENCY, review.rows[3].state)
            setOf(4)
        }
        assertEquals("unit 44", JSONObject((result.beans.single() as AutoSelectBean).definition).getString("tag"))
    }

    @Test fun globalErrorsCannotBeSalvaged() = runBlocking {
        val bad = document(2)
        bad.getJSONArray("outbounds").put(bad.getJSONArray("outbounds").get(0))
        val docs = JSONArray().put(document(1)).put(bad)
        for (input in listOf(docs.toString(), document(1).toString() + " trailing", document(294).toString())) {
            assertTrue(runCatching { QrImportPayload.parse(input) { setOf(0) } }.isFailure)
        }
        val doc = document(2)
        doc.getJSONArray("outbounds").getJSONObject(0).put("proxySettings", JSONObject().put("tag","proxy-2"))
        QrImportPayload.parse(doc.toString()) {
            assertEquals(ProviderReview.State.DEPENDENCY, it.rows[0].state)
            setOf(1)
        }
        Unit
    }
}
