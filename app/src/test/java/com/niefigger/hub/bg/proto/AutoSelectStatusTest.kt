package com.niefigger.hub.bg.proto

import com.niefigger.hub.service.traffic.TrafficLedger
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutoSelectStatusTest {
    private val response = """{"type":"AutoSelect","now":"","all":["a","b"],"auto_select":{
        "strategy":"leastLoad","observer":"burstObservatory","state":"running","tcp_pool":["a"],"udp_pool":[],
        "members":[{"tag":"one","outbound":"a","networks":["tcp"],"state":"available","samples":3,
        "failures":1,"last_check":"2026-01-01T12:00:00.123456789Z","delay_ms":21,"deviation_ms":4},
        {"tag":"two","outbound":"b","networks":["tcp","udp"],"state":"expired","samples":0,"failures":0}]}}"""

    @Test fun emptyNowIsHealthyAndExpiredMeasurementsStayAbsent() {
        val s = AutoSelectStatus.decode(JSONObject(response))
        assertEquals("running", s.state)
        assertEquals("leastLoad", s.strategy)
        assertEquals("burstObservatory", s.observer)
        assertEquals(listOf("a"), s.tcpPool)
        assertTrue(s.udpPool.isEmpty())
        assertEquals(21L, s.members.first().delayMs)
        assertEquals(4L, s.members.first().deviationMs)
        assertEquals("2026-01-01T12:00:00.123456789Z", s.members.first().lastCheck)
        assertNull(s.members.last().delayMs)
        assertNull(s.members.last().lastCheck)
        assertThrows(IllegalArgumentException::class.java) {
            AutoSelectStatus.decode(JSONObject(response.replace("\"udp_pool\":[]", "\"udp_pool\":[\"a\"]")))
        }
    }

    @Test fun logicalTrafficIsChargedOnceAcrossSelectorChanges() {
        val ledger = TrafficLedger(mapOf("auto" to listOf(7L), "other" to listOf(8L)),
            mapOf(7L to TrafficLedger.Bytes(100, 90)))
        val counters = mapOf("proxy" to TrafficLedger.Bytes(), "auto" to TrafficLedger.Bytes(20, 10),
            "other" to TrafficLedger.Bytes(3, 4))
        assertEquals(TrafficLedger.Bytes(120, 100), ledger.profileTotals(counters)[7L])
        assertEquals(TrafficLedger.Bytes(23, 14), ledger.sessionTotal(counters))
    }
}
