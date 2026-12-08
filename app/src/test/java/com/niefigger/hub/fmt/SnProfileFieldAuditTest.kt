package com.niefigger.hub.fmt

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.mieru.MieruBean
import com.niefigger.hub.fmt.ssh.SSHBean
import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.tuic.TuicBean
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import java.lang.reflect.Modifier
import java.io.ByteArrayOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic serialization fixtures, not runnable proxy configurations. */
class SnProfileFieldAuditTest {
    private fun fields(bean: AbstractBean) = bean.javaClass.fields.filter {
        !Modifier.isStatic(it.modifiers) && !Modifier.isTransient(it.modifiers)
    }

    private fun active(bean: AbstractBean, field: String): Boolean {
        if (bean is StandardV2RayBean) {
            if (field in setOf("host", "path", "wsMaxEarlyData", "earlyDataHeaderName", "xhttpMode", "xhttpExtra")) {
                return when (field) {
                    "host" -> bean.type in setOf("ws", "http", "httpupgrade", "xhttp")
                    "path" -> bean.type in setOf("ws", "http", "httpupgrade", "xhttp", "grpc")
                    "wsMaxEarlyData", "earlyDataHeaderName" -> bean.type == "ws"
                    else -> bean.type == "xhttp"
                }
            }
            if (field in setOf("sni", "alpn", "certificates", "allowInsecure", "utlsFingerprint", "realityPubKey", "realityShortId"))
                return bean.security == "tls"
        }
        if (bean is SSHBean) {
            if (field == "password") return bean.authType == SSHBean.AUTH_TYPE_PASSWORD
            if (field in setOf("privateKey", "privateKeyPassphrase")) return bean.authType == SSHBean.AUTH_TYPE_PRIVATE_KEY
        }
        if (bean is MieruBean && field == "mtu") return bean.protocol == "UDP"
        if (bean is TrojanGoBean && field in setOf("host", "path")) return bean.type == "ws"
        return true
    }

    private fun fixtures(schema: SnProfileSchema.Entry): List<AbstractBean> {
        fun bean() = schema.newBean().apply { initializeDefaultValues() }
        val original = bean()
        return when (original) {
            is StandardV2RayBean -> {
                // HTTP shares the V2Ray binary layout even though only TCP is
                // supported for its native runtime. Exercise the serializer, not
                // the runtime capability policy, in these synthetic fixtures.
                val transports = listOf("tcp", "ws", "http", "httpupgrade", "xhttp", "grpc", "kcp")
                transports.flatMap { transport ->
                    listOf("none", "tls").flatMap { security ->
                        val ids = if (original is VMessBean) listOf(-1, 0) else listOf(0)
                        ids.map { id -> (bean() as StandardV2RayBean).apply {
                            this.type = transport
                            this.security = security
                            if (this is VMessBean) alterId = id
                            initializeDefaultValues()
                        } }
                    }
                }
            }
            is SSHBean -> (0..2).map { auth -> (bean() as SSHBean).apply { authType = auth } }
            is MieruBean -> listOf("TCP", "UDP").map { proto -> (bean() as MieruBean).apply { protocol = proto } }
            is TrojanGoBean -> listOf("original", "ws").map { transport -> (bean() as TrojanGoBean).apply { this.type = transport } }
            is HysteriaBean -> (1..2).map { version -> (bean() as HysteriaBean).apply { protocolVersion = version } }
            else -> listOf(original)
        }
    }

    private fun value(field: java.lang.reflect.Field, bean: AbstractBean): Any {
        val old = field.get(bean)
        return when (field.name) {
            "serverAddress" -> "fixture.example.org"
            "serverPort" -> 51820
            "serverPorts" -> "443,5000-5002"
            "realityHybridMode" -> "disabled"
            "realityHybrid" -> false
            else -> when (field.type) {
                String::class.java -> "fixture-${field.name}"
                Int::class.javaObjectType, Int::class.javaPrimitiveType -> (old as? Int ?: 0) + 7
                Boolean::class.javaObjectType, Boolean::class.javaPrimitiveType -> !(old as? Boolean ?: false)
                JSONObject::class.java -> JSONObject().put("fixture", "value")
                else -> error("Unclassified SN field ${field.name}: ${field.type}")
            }
        }
    }

    @Test fun independentFieldsAcrossAllNonWireGuardProfiles() {
        for ((type, schema) in SnProfileSchema.entries) {
            if (type == "wg") continue // independently covered by ShareFieldInventoryTest
            val covered = mutableSetOf<String>()
            for (bean in fixtures(schema)) {
                val selectors = when (bean) {
                    is StandardV2RayBean -> setOf("type", "security", "alterId")
                    is SSHBean -> setOf("authType")
                    is MieruBean -> setOf("protocol")
                    is TrojanGoBean -> setOf("type")
                    is HysteriaBean -> setOf("protocolVersion")
                    else -> emptySet()
                }
                for (field in fields(bean)) {
                    if (!active(bean, field.name) || field.name in selectors) continue
                    // Hybrid has one authoritative mode and a derived legacy boolean.
                    if (bean is StandardV2RayBean && field.name == "realityHybrid") continue
                    val original = field.get(bean)
                    val replacement = value(field, bean)
                    assertNotEquals("$type.${field.name}", original, replacement)
                    try {
                        field.set(bean, replacement)
                        val restored = parseUniversal(bean.toUniversalLink())
                        val actual = field.get(restored)
                        if (replacement is JSONObject) assertEquals("$type.${field.name}", replacement.toString(), actual.toString())
                        else assertEquals("$type.${field.name}", replacement, actual)
                        covered.add(field.name)
                        if (bean is StandardV2RayBean && field.name == "realityHybridMode") {
                            assertFalse((restored as StandardV2RayBean).realityHybrid)
                            covered.add("realityHybrid")
                        }
                    } finally {
                        field.set(bean, original)
                    }
                }
                val restored = parseUniversal(bean.toUniversalLink())
                for (field in fields(bean).filter { it.name in selectors }) {
                    assertEquals("$type.${field.name}", field.get(bean), field.get(restored))
                    covered.add(field.name)
                }
            }
            assertEquals("$type uncovered fields", fields(schema.newBean()).map { it.name }.toSet(), covered)
        }
    }

    @Test fun oldVmessWithoutHybridFieldUsesAuto() {
        val bytes = ByteArrayOutputStream().let { out ->
            com.esotericsoftware.kryo.io.ByteBufferOutput(out).use { b ->
                b.writeInt(4)
                b.writeString("example.org"); b.writeInt(443)
                b.writeString("00000000-0000-4000-8000-000000000001")
                b.writeString(""); b.writeInt(-1)
                b.writeString("tcp"); b.writeString("tls")
                b.writeString("example.org"); b.writeString(""); b.writeString("")
                b.writeBoolean(false); b.writeString("firefox")
                b.writeString("fixture"); b.writeString("abcd")
                b.writeBoolean(false); b.writeString("")
                b.writeInt(0)
                b.writeBoolean(false); b.writeBoolean(false); b.writeInt(0); b.writeInt(1)
                b.writeInt(1); b.writeString("Legacy Reality"); b.writeString(""); b.writeString("")
            }
            out.toByteArray()
        }
        val restored = parseUniversal("sn://vmess?" + SnPayload.encode(bytes)) as VMessBean
        assertEquals("auto", restored.effectiveRealityHybridMode())
        assertTrue(restored.realityHybrid)
        assertEquals("fixture", restored.realityPubKey)
    }

    @Test fun v2rayActiveFieldsSurviveRoomAndFullProfileBackup() = verifyBackupFields(true)

    @Test fun remainingActiveFieldsSurviveRoomAndFullProfileBackup() = verifyBackupFields(false)

    private fun verifyBackupFields(v2ray: Boolean) {
        for ((type, schema) in SnProfileSchema.entries) {
            if (type == "wg" || (schema.newBean() is StandardV2RayBean) != v2ray) continue
            val covered = mutableSetOf<String>()
            val samples = when (schema.newBean()) {
                is SOCKSBean -> (0..2).map { id -> (schema.newBean() as SOCKSBean).apply { initializeDefaultValues(); protocol = id } }
                is NaiveBean -> listOf("https", "quic").map { p -> (schema.newBean() as NaiveBean).apply { initializeDefaultValues(); proto = p } }
                is TuicBean -> (4..5).map { v -> (schema.newBean() as TuicBean).apply { initializeDefaultValues(); protocolVersion = v } }
                else -> fixtures(schema)
            }
            for (bean in samples) {
                val selectors = when (bean) {
                    is StandardV2RayBean -> setOf("type", "security", "alterId")
                    is SSHBean -> setOf("authType")
                    is MieruBean, is SOCKSBean -> setOf("protocol")
                    is TrojanGoBean -> setOf("type")
                    is HysteriaBean, is TuicBean -> setOf("protocolVersion")
                    is NaiveBean -> setOf("proto")
                    else -> emptySet()
                }
                val activeFields = fields(bean).filter { active(bean, it.name) }
                for (field in activeFields) {
                    if (field.name !in selectors) field.set(bean, value(field, bean))
                }
                val bytes = KryoConverters.serialize(bean)
                val row = ProxyEntity(id = 17, groupId = 5, userOrder = 9).putBean(bean)
                val rowBytes = KryoConverters.serialize(row)
                val restored = KryoConverters.deserializeBackup(ProxyEntity(), rowBytes)
                assertEquals(row.type, restored.type)
                assertEquals(17L, restored.id)
                assertEquals(5L, restored.groupId)
                assertEquals(9L, restored.userOrder)
                // Exercise the same per-type converter dispatch as nested profile decoding.
                val room = ProxyEntity(type = row.type).apply { putByteArray(bytes) }.requireBean()
                for (saved in listOf(room, restored.requireBean())) {
                    for (field in activeFields) {
                        val expected = field.get(bean)
                        val actual = field.get(saved)
                        if (expected is JSONObject) assertEquals("$type.${field.name}", expected.toString(), actual.toString())
                        else assertEquals("$type.${field.name}", expected, actual)
                        covered.add(field.name)
                    }
                    assertArrayEquals(bytes, KryoConverters.serialize(saved))
                }
                assertArrayEquals(rowBytes, KryoConverters.serialize(restored))
            }
            assertEquals("$type uncovered fields", fields(schema.newBean()).map { it.name }.toSet(), covered)
        }
    }
}
