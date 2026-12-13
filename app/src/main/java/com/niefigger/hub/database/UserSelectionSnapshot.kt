package com.niefigger.hub.database

import com.niefigger.hub.GroupType
import com.niefigger.hub.fmt.KryoConverters
import com.niefigger.hub.fmt.internal.AutoSelectValidator
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.v2ray.checkedGrpcAuthority
import com.niefigger.hub.subscription.http.SubscriptionPayloadShape
import java.security.MessageDigest
import java.util.UUID

internal enum class UserMemberState { PRESENT, MISSING, AMBIGUOUS, CHANGED, UNSUPPORTED, EXCLUDED }

internal data class UserResolution(val states: Map<UUID, UserMemberState>, val missingControl: Boolean) {
    val empty: Boolean get() = missingControl || UserMemberState.PRESENT !in states.values
    // No runtime capability in this version, including non-empty selections.
    val launchable: Boolean get() = false
}

/** Scalar observations detached from mutable Room objects. All rows must come from one read. */
internal class UserSelectionSnapshot(source: ProxyGroup, rows: List<ProxyEntity>) {
    private data class Candidate(val id: Long, val digest: String?, val automatic: Boolean, val tcp: Boolean)
    private val byUuid: Map<UUID, List<Candidate>>

    init {
        require(source.id > 0 && source.type == GroupType.SUBSCRIPTION && source.subscription != null)
        require(!source.isSelector && source.frontProxy <= 0 && source.landingProxy <= 0)
        require(rows.all { it.groupId == source.id && it.id > 0 } && rows.distinctBy { it.id }.size == rows.size)
        byUuid = rows.mapNotNull { row ->
            val uuid = identity(row.uuid) ?: return@mapNotNull null
            val digest = try { fingerprint(row) } catch (_: Exception) { null }
            uuid to Candidate(row.id, digest, digest != null && automaticServer(row.requireBean()),
                digest != null && supportsProbe(row.requireBean()))
        }.groupBy({ it.first }, { it.second })
    }

    fun eligible(): Map<Long, UUID> = byUuid.mapNotNull { (key, rows) ->
        rows.singleOrNull()?.takeIf { it.digest != null }?.let { it.id to key }
    }.toMap()

    fun choices(): List<SelectionCandidate> = byUuid.mapNotNull { (uuid, rows) ->
        val row = rows.singleOrNull() ?: return@mapNotNull null
        SelectionCandidate(row.id, uuid, row.digest ?: return@mapNotNull null, row.automatic)
    }

    fun select(policy: UserPolicy, selected: List<UUID>, excluded: Set<UUID> = emptySet()): UserAutoSelect {
        require(selected.isNotEmpty() && selected.size + excluded.size <= UserAutoSelect.MAX_MEMBERS)
        require(selected.none { it in excluded })
        val refs = (selected + excluded).map { key ->
            val candidate = requireNotNull(byUuid[key]?.singleOrNull())
            UserMember(key, requireNotNull(candidate.digest),
                if (key in excluded) UserChoice.EXCLUDED else UserChoice.MANUAL)
        }
        return UserAutoSelect(policy, refs).also { it.validate() }
    }

    fun resolve(definition: UserAutoSelect): UserResolution {
        val control = definition.validate()
        val states = definition.members.associate { member ->
            val matches = byUuid[member.uuid]
            member.uuid to when {
                member.choice == UserChoice.EXCLUDED -> UserMemberState.EXCLUDED
                matches == null -> UserMemberState.MISSING
                matches.size != 1 -> UserMemberState.AMBIGUOUS
                matches.single().digest == null -> UserMemberState.UNSUPPORTED
                matches.single().digest != member.digest -> UserMemberState.CHANGED
                member.choice == UserChoice.AUTOMATIC && !matches.single().automatic -> UserMemberState.UNSUPPORTED
                else -> UserMemberState.PRESENT
            }
        }
        return UserResolution(states, control != null && states.none {
            it.key.toString() == control && it.value == UserMemberState.PRESENT
        })
    }

    /** Only actual INSERTs, even during mixed refreshes. Ambiguity is scoped to one owner. */
    fun additions(definition: UserAutoSelect, inserted: Set<Long>): UserAutoSelect {
        definition.validate()
        if (!definition.policy.includeNew || inserted.isEmpty() || definition.members.none { it.choice != UserChoice.EXCLUDED }) return definition
        // An unresolved prior identity might be returning under a fresh UUID, including an exclusion.
        if (definition.members.any { byUuid[it.uuid]?.singleOrNull()?.digest != it.digest }) return definition
        val used = definition.members.mapTo(hashSetOf()) { it.uuid }
        val add = automaticMembers(definition.policy, inserted, used)
        if (definition.members.size + add.size > UserAutoSelect.MAX_MEMBERS) return definition
        val next = definition.copy(members = definition.members + add)
        // A larger group can exceed the sampling budget. Preserve the previous choice
        // without invalidating the independent provider subscription transaction.
        return try { next.validate(); next } catch (_: IllegalArgumentException) { definition }
    }

    fun automaticMembers(policy: UserPolicy, inserted: Set<Long>? = null, used: Set<UUID> = emptySet()): List<UserMember> {
        val frequencies = byUuid.values.flatten().groupingBy { it.digest }.eachCount()
        return byUuid.mapNotNull { (uuid, matches) ->
            val row = matches.singleOrNull() ?: return@mapNotNull null
            if (uuid in used || (inserted != null && row.id !in inserted) || !row.automatic ||
                (policy.monitor != UserMonitor.NONE && !row.tcp) || frequencies[row.digest] != 1) null
            else UserMember(uuid, requireNotNull(row.digest), UserChoice.AUTOMATIC)
        }
    }

    companion object {
        // Observatory opens TCP through every member, even for random and roundRobin.
        private fun supportsProbe(bean: com.niefigger.hub.fmt.AbstractBean): Boolean {
            val network = when (bean) {
                is com.niefigger.hub.fmt.http.HttpBean -> "tcp"
                is StandardV2RayBean -> bean.vlessNetwork
                is com.niefigger.hub.fmt.hysteria.HysteriaBean -> bean.hy2Network
                is com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean -> bean.outboundNetwork
                is com.niefigger.hub.fmt.socks.SOCKSBean ->
                    if (bean.protocol < com.niefigger.hub.fmt.socks.SOCKSBean.PROTOCOL_SOCKS5) "tcp" else bean.outboundNetwork
                else -> return false
            }
            return network.orEmpty().trim() in setOf("", "tcp")
        }


        fun identity(value: String): UUID? = try {
            UUID.fromString(value).takeIf { it.toString().equals(value, true) && it != UUID(0, 0) }
        } catch (_: IllegalArgumentException) { null }

        private fun fingerprint(row: ProxyEntity): String {
            require(row.type in setOf(ProxyEntity.TYPE_VMESS, ProxyEntity.TYPE_TROJAN, ProxyEntity.TYPE_HTTP,
                ProxyEntity.TYPE_SS, ProxyEntity.TYPE_SOCKS, ProxyEntity.TYPE_HYSTERIA))
            require(row.chainBean == null && row.configBean == null && row.autoSelectBean == null)
            val bean = row.requireBean()
            require(bean.customConfigJson.isNullOrBlank() && bean.customOutboundJson.isNullOrBlank())
            when (bean) {
                is StandardV2RayBean -> {
                    require(bean.outboundDialer.isNullOrEmpty() && bean.security in setOf("none", "", "tls"))
                    require(bean.realityPubKey.isNullOrEmpty() || bean.security == "tls")
                    if (bean.type == "grpc") checkedGrpcAuthority(bean.grpcAuthority)
                }
                is com.niefigger.hub.fmt.shadowsocks.ShadowsocksBean ->
                    require(bean.plugin.isNullOrEmpty() && bean.outboundDialer.isNullOrEmpty())
                is com.niefigger.hub.fmt.hysteria.HysteriaBean -> require(bean.outboundDialer.isNullOrEmpty())
                is com.niefigger.hub.fmt.socks.SOCKSBean -> require(bean.outboundDialer.isNullOrEmpty())
                else -> error("Unsupported participant")
            }
            AutoSelectValidator.validatePhysical(bean)
            val host = bean.serverAddress
            require(!SubscriptionPayloadShape.isLoopback(host) && host != "0.0.0.0" && host != "::")
            val copy = bean.clone().apply { name = "" }
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(row.type.toByte())
            return digest.digest(KryoConverters.serialize(copy)).joinToString("") { "%02x".format(it) }
        }

        private fun automaticServer(bean: com.niefigger.hub.fmt.AbstractBean): Boolean {
            // Realm introduces separate STUN and rendezvous destinations.
            if (bean is com.niefigger.hub.fmt.hysteria.HysteriaBean && !bean.hy2Realm.isNullOrBlank()) return false
            return automaticAddress(bean.serverAddress) || automaticDomain(bean.serverAddress)
        }

        private val label = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
        private val special = setOf("localhost", "local", "localdomain", "lan", "home", "internal",
            "corp", "private", "intranet", "arpa", "invalid", "test", "example", "onion", "alt",
            "example.org", "example.com", "example.net")

        // Syntax only. The native dialer must separately enforce the resolved address scope.
        internal fun automaticDomain(host: String): Boolean {
            if (host.length !in 3..253 || '.' !in host) return false
            val parts = host.split('.')
            if (!parts.all(label::matches) || !parts.last().first().isLetter()) return false
            val name = host.lowercase()
            return special.none { name == it || name.endsWith(".$it") }
        }

        // Only numeric literals. Restrict IPv6 to allocated global unicast space,
        // excluding transition, protocol-assignment and documentation prefixes.
        internal fun automaticAddress(host: String): Boolean {
            if (':' !in host) return publicIPv4(host)
            if (host.length > 39 || host.any { it !in "0123456789abcdefABCDEF:" }) return false
            val address = try { java.net.InetAddress.getByName(host) }
                catch (_: java.net.UnknownHostException) { return false }
            if (address !is java.net.Inet6Address) return false
            val bytes = address.address
            val prefix = java.nio.ByteBuffer.wrap(bytes).int
            if (prefix ushr 29 != 1 || prefix ushr 16 == 0x2002 || prefix == 0x20010db8 ||
                (prefix ushr 9) == (0x20010000 ushr 9) || (prefix ushr 12) == (0x3fff0000 ushr 12)) return false
            // AS112 direct delegation (2620:4f:8000::/48).
            return prefix != 0x2620004f || bytes[4].toInt() != -128 || bytes[5].toInt() != 0
        }

        internal fun publicIPv4(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            val (a, b, c) = parts.map { part ->
                val n = part.toIntOrNull() ?: return false
                if (n !in 0..255 || n.toString() != part) return false
                n
            }
            return a in 1..223 && a != 10 && a != 127 &&
                !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
                !(a == 172 && b in 16..31) && !(a == 192 && (b == 168 ||
                    b == 0 && c in setOf(0, 2) || b == 88 && c == 99 || b == 31 && c == 196 ||
                    b == 52 && c == 193 || b == 175 && c == 48)) &&
                !(a == 198 && (b in 18..19 || b == 51 && c == 100)) &&
                !(a == 203 && b == 0 && c == 113)
        }
    }
}
