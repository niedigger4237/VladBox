package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.Key
import org.junit.Assert.*
import org.junit.Test

class ManagedInboundPolicyTest {
    private fun plan(mode: String, test: Boolean = false, mixed: Int = 10808, socks: Int = 10809, transparent: Int = 9898) =
        ManagedInboundPolicy.plan(mode, test, mixed, socks, transparent)

    private val mixed = """{"type":"mixed","tag":"mixed-in","listen":"127.0.0.1","listen_port":10808}"""
    private val tun = """{"type":"tun","tag":"tun-in","interface_name":"asterisk0","auto_route":true,"auto_redirect":true}"""
    private val socks = """{"type":"socks","tag":"socks-in","listen":"127.0.0.1","listen_port":10809}"""
    private val transparent = """{"type":"tproxy","tag":"tproxy-in","listen":"::","listen_port":9898}"""
    private fun check(mode: String, vararg entries: String) {
        val json = JsonParser.parseString("""{"inbounds":[${entries.joinToString(",")}]}""").asJsonObject
        ManagedInboundPolicy.validate(json, plan(mode), "asterisk0")
    }

    @Test fun allManagedModesHaveTheExpectedEntries() {
        check(Key.MODE_VPN, mixed, tun)
        check(Key.MODE_PROXY, mixed)
        check(Key.MODE_ROOT_TUN, mixed, tun)
        check(Key.MODE_ROOT_TPROXY, mixed, transparent)
        check(Key.MODE_ROOT_TUN2SOCKS, mixed, socks)
        check(Key.MODE_ROOT_BPF2SOCKS, mixed, socks)
        assertEquals(listOf("tun-in", TAG_MIXED), plan(Key.MODE_VPN).entryTags)
        assertEquals(listOf(TAG_MIXED, TAG_SOCKS_HELPER), plan(Key.MODE_ROOT_TUN2SOCKS).entryTags)
        assertEquals(listOf("tproxy-in", TAG_MIXED), plan(Key.MODE_ROOT_TPROXY).entryTags)
        assertTrue(plan(Key.MODE_ROOT_TUN, true).entryTags.isEmpty())
    }

    @Test fun rejectsPortConflictsAndInvalidPorts() {
        assertTrue(runCatching { plan(Key.MODE_ROOT_TUN2SOCKS, socks = 10808) }.isFailure)
        assertTrue(runCatching { plan(Key.MODE_ROOT_TPROXY, transparent = 10808) }.isFailure)
        assertTrue(runCatching { plan(Key.MODE_VPN, mixed = 0) }.isFailure)
        assertTrue(runCatching { plan(Key.MODE_ROOT_BPF2SOCKS, socks = 65536) }.isFailure)
        assertEquals(listOf(TAG_MIXED), plan(Key.MODE_PROXY, socks = 10808).entryTags)
    }

    @Test fun rejectsBrokenMergedInbounds() {
        assertTrue(runCatching { check(Key.MODE_VPN, mixed) }.isFailure)
        assertTrue(runCatching { check(Key.MODE_ROOT_TUN, mixed, tun.replace("asterisk0", "wrong")) }.isFailure)
        assertTrue(runCatching { check(Key.MODE_ROOT_TPROXY, mixed, transparent.replace("9898", "9999")) }.isFailure)
        assertTrue(runCatching { check(Key.MODE_ROOT_TUN2SOCKS, mixed, socks.replace("127.0.0.1", "0.0.0.0")) }.isFailure)
        assertTrue(runCatching { check(Key.MODE_ROOT_BPF2SOCKS, mixed, socks.replace("10809", "10810")) }.isFailure)
        assertTrue(runCatching { check(Key.MODE_PROXY, mixed, mixed) }.isFailure)
        assertTrue(runCatching { check(Key.MODE_PROXY, mixed, socks) }.isFailure)
    }

    @Test fun extraCustomInboundIsAllowed() {
        check(Key.MODE_VPN, mixed, tun, """{"type":"http","tag":"custom-http","listen":"127.0.0.1","listen_port":8080}""")
    }
}
