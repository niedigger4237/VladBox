package com.niefigger.hub.subscription.refresh

import com.niefigger.hub.GroupType
import com.niefigger.hub.database.*
import com.niefigger.hub.fmt.internal.AutoSelectAdmission
import com.niefigger.hub.fmt.v2ray.VMessBean
import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UserAutoSelectTest {
    private val group = ProxyGroup(id = 8, type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean())
    private fun key(i: Int) = UUID(1, i.toLong())
    private val credential = "00000000-0000-4000-8000-000000000001"
    private val random = UserPolicy(UserStrategy.random)
    private fun leaf(i: Int, host: String = "node$i.example.org") =
        ProxyEntity(id = i.toLong(), groupId = group.id, uuid = key(i).toString()).putBean(VMessBean().apply {
            name = "label"
            serverAddress = host
            serverPort = 443
            uuid = credential
            alterId = -1
            initializeDefaultValues()
        })

    private fun invalid(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    @Test fun explicitSelectionFromFlatSubscription() = runBlocking {
        val links = (1..27).joinToString("\n") {
            val host = when (it) { 1 -> "127.0.0.1"; 2 -> "[::1]"; else -> "server$it.example.org" }
            "vless://$credential@$host:443?encryption=none#Super_Balancer"
        }
        val beans = requireNotNull(SubscriptionFormatParser.parseRaw(links, allowAutoSelectDefinitions = true))
        val rows = beans.mapIndexed { index, bean ->
            bean.initializeDefaultValues()
            ProxyEntity(id = index + 1L, groupId = 8, uuid = key(index + 1).toString()).putBean(bean)
        }
        val source = UserSelectionSnapshot(group, rows)
        assertEquals(27, rows.size)
        assertEquals(25, source.eligible().size)
        invalid { source.select(random, listOf(key(1))) }
        val first = source.select(random, listOf(key(7), key(4)))
        val second = source.select(random, listOf(key(4), key(9)))
        assertNotEquals(first, second)
        assertFalse(first.policy.includeNew)
        assertEquals(listOf(key(7), key(4)), first.members.map { it.uuid })
        assertFalse(source.resolve(first).empty)
        assertFalse(source.resolve(first).launchable)
        val bytes = first.encode()
        val content = bytes.toString(Charsets.ISO_8859_1)
        assertFalse(content.contains(credential) || content.contains("server7") || content.contains("Super_Balancer"))
        assertEquals(first, UserAutoSelect.decode(bytes))
    }

    @Test fun allStrategiesAndMonitors() {
        val source = UserSelectionSnapshot(group, listOf(leaf(1)))
        for (strategy in UserStrategy.values()) for (kind in UserMonitor.values()) {
            val load = if (strategy == UserStrategy.leastLoad)
                """{"maxRTT":"3s","expected":1,"baselines":["3s"],"tolerance":1,"costs":[{"match":"abc","value":2}]}""" else "{}"
            val settings = when (kind) {
                UserMonitor.NONE -> "{}"
                UserMonitor.OBSERVATORY -> """{"probeInterval":"30s","enableConcurrency":true}"""
                UserMonitor.BURST -> """{"pingConfig":{"interval":"8h","sampling":1,"timeout":"3s","httpMethod":"HEAD"}}"""
            }
            val policy = UserPolicy(strategy, kind, settings, load)
            if (kind == UserMonitor.NONE && strategy in setOf(UserStrategy.leastLoad, UserStrategy.leastPing)) {
                invalid { source.select(policy, listOf(key(1))) }
            } else {
                val group = source.select(policy, listOf(key(1)))
                assertEquals(group, UserAutoSelect.decode(group.encode()))
            }
        }
        invalid { source.select(random.copy(loadSettings = """{"expected":1}"""), listOf(key(1))) }
        invalid { source.select(random.copy(monitor = UserMonitor.BURST,
            observerSettings = """{"pingConfig":{"connectivity":"https://example.org"}}"""), listOf(key(1))) }
    }

    @Test fun rejectCorruptVersionsAndForgedImports() {
        val data = UserAutoSelect(random, emptyList()).encode()
        for (bytes in listOf(data.copyOf(3), data + 0.toByte(), data.clone().apply { this[3] = 2 }, ByteArray(300000))) {
            invalid { UserAutoSelect.decode(bytes) }
        }
        invalid { AutoSelectAdmission.check(JSONObject("""{"outbounds":[{"type":"user_auto_select"}]}""")) }
        invalid { UserAutoSelect(random.copy(loadSettings = """{"type":"direct"}"""), emptyList()).encode() }
    }

    @Test fun identityIsNotNamePositionOrPort() {
        val first = leaf(1)
        val groupModel = UserSelectionSnapshot(group, listOf(first, leaf(2))).select(random, listOf(key(1)))
        first.requireBean().name = "renamed"
        val frozen = UserSelectionSnapshot(group, listOf(leaf(2), first))
        first.requireBean().serverAddress = "other.example.org"
        assertFalse(frozen.resolve(groupModel).empty)
        fun resolve(vararg rows: ProxyEntity) = UserSelectionSnapshot(group, rows.toList()).resolve(groupModel)
        assertEquals(UserMemberState.CHANGED, resolve(first).states[key(1)])
        assertEquals(UserMemberState.MISSING, resolve(leaf(2, "node1.example.org")).states[key(1)])
        assertEquals(UserMemberState.AMBIGUOUS, resolve(first, leaf(2).copy(uuid = first.uuid)).states[key(1)])
        assertTrue(resolve().empty)
        assertFalse(resolve().launchable)
        assertEquals(groupModel, UserAutoSelect.decode(groupModel.encode()))
    }

    @Test fun denyTopologyOverridesAndSelfReferences() {
        for (type in listOf(ProxyEntity.TYPE_AUTO_SELECT, ProxyEntity.TYPE_CONFIG, ProxyEntity.TYPE_CHAIN)) {
            assertTrue(UserSelectionSnapshot(group, listOf(leaf(1).copy(type = type))).eligible().isEmpty())
        }
        invalid { UserSelectionSnapshot(group.copy(isSelector = true), listOf(leaf(1))) }
        invalid { UserSelectionSnapshot(group.copy(frontProxy = 1), listOf(leaf(1))) }
        invalid { UserSelectionSnapshot(group, listOf(leaf(1).copy(groupId = 2))) }
        val rows = listOf(leaf(1).apply { vmessBean!!.outboundDialer = "self" },
            leaf(2).apply { vmessBean!!.customConfigJson = """{"type":"direct"}""" },
            leaf(3).apply { vmessBean!!.allowInsecure = true }, leaf(4).copy(uuid = ""))
        assertTrue(UserSelectionSnapshot(group, rows).eligible().isEmpty())
        val valid = UserSelectionSnapshot(group, listOf(leaf(1)))
        invalid { valid.select(random, listOf(key(1), key(1))) }
        invalid { valid.select(random, emptyList()) }
    }

    @Test fun automaticSelectionIsAdditiveAndConservative() {
        val base = listOf(leaf(1), leaf(2), leaf(3, "9.9.9.9"))
        val original = UserSelectionSnapshot(group, base).select(random, listOf(key(1)), setOf(key(2)))
        val next = UserSelectionSnapshot(group, base + leaf(4, "8.8.8.8") + leaf(5, "127.0.0.1") + leaf(6))
        val inserted = setOf(4L, 5L, 6L)
        assertEquals(original, next.additions(original, inserted))
        val enabled = original.copy(policy = random.copy(includeNew = true))
        val updated = next.additions(enabled, inserted)
        assertEquals(listOf(key(1), key(2), key(4)), updated.members.map { it.uuid })
        assertEquals(UserChoice.AUTOMATIC, updated.members.last().choice)
        assertEquals(UserMemberState.EXCLUDED, next.resolve(updated).states[key(2)])
        assertEquals(updated, next.additions(updated, inserted))
        val returning = UserSelectionSnapshot(group, listOf(leaf(1), leaf(4, "8.8.8.8")))
        assertEquals(enabled, returning.additions(enabled, inserted))
        for (host in listOf("localhost", "127.0.0.1", "10.1.1.1", "172.16.0.1", "192.168.1.1",
            "169.254.1.2", "100.64.0.1", "198.18.0.1", "0.0.0.0", "224.1.1.1", "192.0.2.1",
            "203.0.113.1", "198.51.100.1", "255.255.255.255", "::1", "fe80::1", "fd01::1", "08.8.8.8")) {
            assertFalse(host, UserSelectionSnapshot.publicIPv4(host))
        }
    }
}
