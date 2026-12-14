package com.niefigger.hub.fmt

import com.google.gson.JsonParser
import com.niefigger.hub.Key
import com.niefigger.hub.SingBoxOptions.*
import com.niefigger.hub.bg.root.RootDaemon
import com.niefigger.hub.bg.root.RootNativeDnsCachePolicy
import com.niefigger.hub.bg.root.RootServiceControlCyclePolicy
import com.niefigger.hub.config.dns.BootstrapDnsPolicy
import com.niefigger.hub.config.dns.DnsRoutingPolicy
import com.niefigger.hub.database.*
import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.v2ray.VMessBean
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class UserRuntimeTest {
    private val source = ProxyGroup(id = 8, type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean())
    private val local = ProxyGroup(id = 9)
    private fun key(i: Int) = UUID(4, i.toLong())
    private val logical = ProxyEntity(id = 42, uuid = key(42).toString(), groupId = 9,
        type = ProxyEntity.TYPE_USER_AUTO_SELECT, tx = 22, rx = 33)
    private val rows = (1..27).map { i ->
        ProxyEntity(id = i.toLong(), groupId = 8, uuid = key(i).toString()).putBean(VMessBean().apply {
            name = "fixture"
            serverAddress = when (i) { 1 -> "127.0.0.1"; 2 -> "::1"; else -> "192.0.2.$i" }
            serverPort = 1
            uuid = "00000000-0000-4000-8000-000000000001"
            alterId = -1
            initializeDefaultValues()
        })
    }
    private val snapshot = UserSelectionSnapshot(source, rows)
    private fun model(strategy: UserStrategy, indices: IntRange = 3..27): UserAutoSelectRow {
        val policy = when (strategy) {
            UserStrategy.leastLoad -> UserPolicy(strategy, UserMonitor.BURST,
                """{"pingConfig":{"sampling":1,"timeout":"3s","interval":"8h","destination":"https://probe.invalid/204",
                    "connectivity":"https://control.invalid/204","connectivityOutbound":"${key(3)}"}}""",
                """{"expected":1,"maxRTT":"3s","baselines":["3s"],"tolerance":1}""")
            UserStrategy.leastPing -> UserPolicy(strategy, UserMonitor.OBSERVATORY,
                """{"probeURL":"https://probe.invalid/204","probeInterval":"1m","enableConcurrency":true}""")
            else -> UserPolicy(strategy)
        }
        return UserAutoSelectRow(3, logical.uuid, source.id, 1,
            snapshot.select(policy, indices.map(::key)).encode(), logicalId = logical.id)
    }

    @Test fun sameNumericIdNeverAliasesPhysicalProfile() {
        val owner = model(UserStrategy.random)
        val first = UserRuntimePlan.resolve(logical, owner, local, source, rows)
        assertTrue(owner.id in first.dependencies)
        assertFalse(logical.id in first.dependencies)
        val second = logical.copy(id = 43, uuid = key(43).toString())
        val other = model(UserStrategy.roundRobin, 5..9).copy(id = 42, logicalId = 43, uuid = second.uuid)
        val next = UserRuntimePlan.resolve(second, other, local.copy(isSelector = true), source, rows)
        assertEquals(5, next.dependencies.size)
        assertNotEquals(first.digest, next.digest)
        assertThrows(IllegalArgumentException::class.java) { UserRuntimePlan.resolve(logical, other, local, source, rows) }
        assertThrows(IllegalArgumentException::class.java) { UserRuntimePlan.resolve(logical, owner.copy(uuid = other.uuid), local, source, rows) }
        assertEquals(22L, logical.tx)
        assertEquals(33L, logical.rx)
        assertFalse(logical.haveLink())
        assertThrows(IllegalArgumentException::class.java) { BackupImportPlan.validateRuntimeAdmission(listOf(logical)) }
    }

    @Test fun staleMembershipChangesIdentityAndNeverReusesOldSecrets() {
        val owner = model(UserStrategy.random)
        fun resolve(data: List<ProxyEntity>, row: UserAutoSelectRow = owner) =
            UserRuntimePlan.resolve(logical, row, local, source, data)
        val original = resolve(rows)
        assertEquals(original.digest, resolve(rows.reversed()).digest)
        assertNotEquals(original.digest, resolve(rows, owner.copy(revision = 2)).digest)
        assertNotEquals(original.digest, resolve(rows, model(UserStrategy.roundRobin)).digest)
        rows[2].vmessBean!!.serverAddress = "replacement.invalid"
        rows[3].vmessBean!!.outboundDialer = "hidden"
        val changed = resolve(rows.dropLast(1) + rows[4].copy(id = 100))
        assertEquals(21, changed.native.members.size)
        assertFalse(changed.dependencies.any { it in setOf(3L, 4L, 5L, 27L) })
        assertNotEquals(original.digest, changed.digest)
        assertEquals("192.0.2.3", original.native.members.first().proxy.serverAddress)
        assertThrows(IllegalArgumentException::class.java) { resolve(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { resolve(rows, owner.copy(sourceId = null)) }
        assertThrows(IllegalArgumentException::class.java) { resolve(rows, model(UserStrategy.leastLoad)) }
    }

    @Test fun addressScopeRequiresNumericGlobalDestinations() {
        for (host in listOf("2001:4860:4860::8888", "2606:4700:4700::1111", "8.8.8.8"))
            assertTrue(host, UserSelectionSnapshot.automaticAddress(host))
        for (host in listOf("localhost", "server.example.org", "127.0.0.1", "192.168.0.1", "0.0.0.0", "::",
            "::1", "64:ff9b::1", "2001:db8::1", "2002:7f00:1::", "2001::1", "3fff::1", "::ffff:127.0.0.1",
            "fd00::1", "fe80::1", "ff02::1", "fe80::1%wlan0"))
            assertFalse(host, UserSelectionSnapshot.automaticAddress(host))
    }

    @Test fun userKotlinToNativeContract() = renderContract(false)
    @Test fun refreshedKotlinToNativeContract() = renderContract(true)

    @Test fun automaticKotlinToNativeContract() = renderContract(false, true)

    @Test fun localAndAmbiguousNamesAreNeverAutomatic() {
        for (name in listOf("intranet", "node.local", "x.LOCALHOST", "home.arpa", "x.invalid",
            "10.0.0.1", "127.1", "0x7f.0x1", "node.net.", "a..net", "a.-net", "::ffff:127.0.0.1"))
            assertFalse(name, UserSelectionSnapshot.automaticDomain(name))
        assertTrue(UserSelectionSnapshot.automaticDomain("edge-4.tunnel.NET"))
    }

    private fun domainRows(): List<ProxyEntity> {
        val beans = listOf(
            VMessBean().apply { alterId = -1; uuid = key(4).toString(); type = "grpc"; grpcAuthority = "auth.invalid" },
            VMessBean().apply { uuid = key(5).toString() },
            com.niefigger.hub.fmt.trojan.TrojanBean().apply { password = "fixture" },
            com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean().apply { method = "aes-128-gcm"; password = "fixture" },
            com.niefigger.hub.fmt.hysteria.HysteriaBean().apply { authPayload = "fixture" },
            com.niefigger.hub.fmt.socks.SOCKSBean(),
            com.niefigger.hub.fmt.http.HttpBean(),
        )
        return beans.mapIndexed { index, bean ->
            val i = index + 4
            bean.serverAddress = "node$i.nf-fixture.net"
            bean.serverPort = 443
            bean.initializeDefaultValues()
            ProxyEntity(id = i.toLong(), groupId = 8, uuid = key(i).toString()).putBean(bean)
        }
    }

    @Test fun auxiliaryRealmIsNotAutomaticallyTrusted() {
        val extra = domainRows().single { it.id == 8L }
        (extra.requireBean() as com.niefigger.hub.fmt.hysteria.HysteriaBean).hy2Realm = "{}"
        assertFalse(UserSelectionSnapshot(source, listOf(extra)).choices().single().automatic)
    }

    @Test fun mixedXhttpContract() = renderContract(false, true, true)

    private fun renderContract(refreshed: Boolean, automatic: Boolean = false, xhttp: Boolean = false) {
        fun VMessBean.duplex() {
            type = "xhttp"
            xhttpMode = "stream-one"
            security = "tls"
            sni = "edge.invalid"
            alpn = "h2"
            path = "/pipe"
        }
        if (xhttp) rows[2].vmessBean!!.duplex()
        val prefix = if (xhttp) "mixed" else if (automatic) "automatic" else if (refreshed) "refreshed" else "user"
        // One rotation, one removal and a new manual candidate. Keep probes on TEST-NET.
        fun replacement(i: Int) = ProxyEntity(id = i.toLong(), groupId = 8,
            uuid = key(i).toString()).putBean(rows[3].requireBean().clone().apply {
                serverAddress = "198.51.100.$i"
            })
        val current = if (automatic) rows.take(3) + domainRows().also {
            if (xhttp) it.first().vmessBean!!.duplex()
        } else if (refreshed) rows.filterNot { it.id in setOf(4L, 27L) }.reversed() +
            replacement(4) + replacement(28) else rows
        val expectedKeys = if (automatic) (3..10).toList() else if (refreshed) listOf(3) + (5..26) + 28 else (3..27).toList()
        val modes = listOf(Key.MODE_VPN, Key.MODE_ROOT_TUN, Key.MODE_ROOT_TPROXY,
            Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS)
        val directory = System.getenv("NF_AUTO_SELECT_FIXTURES")?.let { File(it).apply { mkdirs() } }
        for (strategy in UserStrategy.values()) {
            val owner = model(strategy)
            val configured = if (automatic) {
                val base = UserAutoSelect.decode(model(strategy, 3..3).definition)
                val next = UserSelectionSnapshot(source, current)
                val initial = if (xhttp) next.select(base.policy, listOf(key(3))) else base
                val updated = next.additions(initial.copy(policy = base.policy.copy(includeNew = true)), (4L..10L).toSet())
                assertEquals(7, updated.members.count { it.choice == UserChoice.AUTOMATIC })
                owner.copy(revision = 2, definition = updated.encode())
            } else if (refreshed) {
                val next = UserSelectionSnapshot(source, current)
                val candidate = next.choices().single { it.id == 28L }
                val updated = next.applyEdit(UserAutoSelect.decode(owner.definition), SelectionEdit.Include(candidate))
                owner.copy(revision = 2, definition = updated.encode())
            } else owner
            val saved = SelectionBackup.encode(current + logical, listOf(source, local), listOf(configured))
            val restored = SelectionBackup.decode(org.json.JSONArray(saved), current, listOf(source, local))
            val resolved = UserRuntimePlan.resolve(restored.logical.single(), restored.owners.single(), local, source, current)
            assertEquals(UserRuntimePlan.resolve(logical, configured, local, source, current).digest, resolved.digest)
            for ((index, mode) in modes.withIndex()) {
                val selector = index % 2 == 1
                val groupTag = if (selector) "auto" else TAG_PROXY
                val group = AutoSelectRuntime.render(resolved.native, logical.id, groupTag,
                    mutableListOf("nf-member-42-1"), false, false, "prefer_ipv4")
                assertEquals(expectedKeys.size, group.ingress.size)
                val plan = ManagedInboundPolicy.plan(mode, false, 1081, 1082, 1083)
                val options = MyOptions().apply {
                    inbounds = managedInbounds(plan, LOCALHOST, { include_interface = listOf("lo") }) {
                        address = listOf("172.19.0.1/28")
                        stack = "mixed"
                        mtu = 1500
                    }
                    outbounds = group.outbounds.toMutableList()
                    if (selector) outbounds.add(0, Outbound_SelectorOptions().apply {
                        type = "selector"
                        tag = TAG_PROXY
                        default_ = groupTag
                        outbounds = listOf(groupTag, "ordinary")
                    })
                    if (selector) outbounds.add(Outbound_SocksOptions().apply {
                        type = "socks"
                        tag = "ordinary"
                        server = LOCALHOST
                        server_port = 1
                    })
                    dns = DNSOptions().apply {
                        servers = listOf(DNSServerOptions().apply { tag = "dns-direct"
                            type = if (automatic) "hosts" else "local"
                            if (automatic) _hack_config_map["predefined"] =
                                (4..10).associate { "node$it.nf-fixture.net" to listOf("127.0.0.1", "fd00::1") }
                        })
                        final_ = "dns-direct"
                    }
                    route = RouteOptions().apply {
                        default_domain_resolver = "dns-direct"
                        final_ = TAG_PROXY
                        rules = listOf(Rule_DefaultOptions().apply {
                            domain_suffix = listOf("user.invalid")
                            outbound = TAG_PROXY
                        })
                    }
                }
                val raw = serializeManagedConfig(options) { "" }
                val json = raw
                val root = JsonParser.parseString(json).asJsonObject
                ManagedConfigReferences.check(root)
                ManagedInboundPolicy.validate(root, plan, RootDaemon.TUN_DEVICE)
                ModernDnsValidation.check(root)
                assertFalse(json.contains("provider-inbound") || json.contains("dns-query") || json.contains("fallback"))
                assertTrue(json.contains("user.invalid"))
                assertEquals("dns-direct", root.getAsJsonObject("dns")["final"].asString)
                val nodes = root.getAsJsonArray("outbounds").map { it.asJsonObject }
                val auto = nodes.single { it["type"].asString == "auto_select" }
                val members = auto.getAsJsonArray("members").map { it.asJsonObject }
                if (xhttp) assertEquals(2, nodes.count { it.getAsJsonObject("transport")?.get("type")?.asString == "xhttp" })
                val guarded = if (automatic) members.drop(1).map { it["outbound"].asString } else emptyList()
                for (node in nodes) {
                    if (node["tag"].asString in guarded) assertTrue(node["nf_public_server_only"].asBoolean)
                    else assertFalse(node.has("nf_public_server_only"))
                }
                assertEquals(expectedKeys.size, members.size)
                assertEquals(expectedKeys.map { key(it).toString() }, members.map { it["tag"].asString })
                assertFalse(nodes.any { it["type"].asString == "direct" || it["tag"].asString == "nf-member-42-1" })
                assertEquals(strategy.name, auto["strategy"].asString)
                if (strategy == UserStrategy.leastLoad)
                    assertEquals(members.first()["outbound"], auto.getAsJsonObject("observer")["connectivity_outbound"])
                assertFalse(RootServiceControlCyclePolicy.requiresFullCycle(true, true, json))
                assertNull(RootNativeDnsCachePolicy.scope(json, "tun", "a".repeat(64), "1", true, true, true, selector, false))
                directory?.resolve("$prefix-$strategy-$index.json")?.writeText(json)
            }
        }
    }
}
