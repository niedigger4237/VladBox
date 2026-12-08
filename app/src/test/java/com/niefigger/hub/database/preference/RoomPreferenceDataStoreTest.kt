package com.niefigger.hub.database.preference

import androidx.preference.PreferenceDataStore
import com.niefigger.hub.ktx.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class RoomPreferenceDataStoreTest {
    private class FakeDao : KeyValuePair.Dao {
        val rows = linkedMapOf<String, KeyValuePair>()
        val calls = mutableListOf<String>()
        var failure: Exception? = null
        override fun all() = rows.values.toList()
        override fun get(key: String): KeyValuePair? {
            calls.add("get:$key")
            return rows[key]
        }
        override fun put(value: KeyValuePair): Long {
            calls.add("put:${value.key}")
            failure?.let { throw it }
            rows[value.key] = value
            return 1L
        }
        override fun delete(key: String): Int {
            calls.add("delete:$key")
            failure?.let { throw it }
            return if (rows.remove(key) != null) 1 else 0
        }
        override fun reset(): Int {
            calls.add("reset")
            failure?.let { throw it }
            val count = rows.size
            rows.clear()
            return count
        }
        override fun insert(list: List<KeyValuePair>) {
            list.forEach { rows[it.key] = it }
        }
    }

    private fun listener(block: (PreferenceDataStore, String) -> Unit) =
        object : OnPreferenceDataStoreChangeListener {
            override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) =
                block(store, key)
        }

    @Test fun typedWritesPersistBeforeRevisionAndListenerDelivery() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao, observable = true)
        val delivered = mutableListOf<Pair<String, Long>>()
        store.registerChangeListener(listener { sender, key ->
            assertSame(store, sender)
            assertNotNull(dao.rows[key])
            assertEquals("put:$key", dao.calls.last())
            delivered.add(key to store.observableRevision)
        })
        store.putBoolean("bool", true)
        store.putFloat("float", 1.25f)
        store.putInt("int", 19)
        store.putLong("long", 9000000000L)
        store.putString("string", "fixture")
        store.putStringSet("set", linkedSetOf("a", "bb"))
        assertEquals(listOf("bool" to 1L, "float" to 2L, "int" to 3L,
            "long" to 4L, "string" to 5L, "set" to 6L), delivered)
        assertEquals(KeyValuePair.TYPE_LONG, dao.rows["int"]!!.valueType)
        assertEquals(true, store.getBoolean("bool"))
        assertEquals(1.25f, store.getFloat("float")!!, 0f)
        assertEquals(19, store.getInt("int")!!)
        assertEquals(9000000000L, store.getLong("long")!!)
        assertEquals("fixture", store.getString("string"))
        assertEquals(setOf("a", "bb"), store.getStringSet("set"))
        assertEquals(6L, store.observableRevision)
    }

    @Test fun nullableWritesAndMissingRemoveStillDeliverAfterDelete() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao, observable = true)
        val delivered = mutableListOf<String>()
        store.registerChangeListener(listener { _, key ->
            assertNull(dao.rows[key])
            assertEquals("delete:$key", dao.calls.last())
            delivered.add(key)
            assertEquals(delivered.size.toLong(), store.observableRevision)
        })
        store.putBoolean("b", null)
        store.putFloat("f", null)
        store.putInt("i", null)
        store.putLong("l", null)
        store.putString("s", null)
        store.putStringSet("set", null)
        store.remove("absent")
        assertEquals(listOf("b", "f", "i", "l", "s", "set", "absent"), delivered)
    }

    @Test fun resetInvalidatesEvenWhenEmptyButDoesNotDeliverKeyEvents() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao, observable = true)
        store.putString("a", "b")
        store.registerChangeListener(listener { _, _ -> error("unexpected reset event") })
        assertEquals(1, store.reset())
        assertTrue(dao.rows.isEmpty())
        assertEquals(2L, store.observableRevision)
        assertEquals(0, store.reset())
        assertEquals(3L, store.observableRevision)
    }

    @Test fun nonobservableStoreStillDeliversListenersWithoutRevision() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao)
        var delivered = 0
        val callback = listener { _, _ -> delivered++ }
        store.registerChangeListener(callback)
        store.registerChangeListener(callback)
        store.putString("a", "b")
        store.putString("a", "b")
        store.unregisterChangeListener(callback)
        store.remove("a")
        assertEquals(2, delivered)
        assertEquals(0L, store.observableRevision)
    }

    @Test fun listenerMutationUsesSnapshotAndDoesNotHoldMonitorDuringCallback() {
        val store = RoomPreferenceDataStore(FakeDao(), observable = true)
        val events = mutableListOf<String>()
        val executor = Executors.newSingleThreadExecutor()
        val later = listener { _, _ -> events.add("later") }
        lateinit var first: OnPreferenceDataStoreChangeListener
        first = listener { _, _ ->
            events.add("first")
            executor.submit {
                store.unregisterChangeListener(first)
                store.registerChangeListener(later)
            }.get(5, TimeUnit.SECONDS)
        }
        try {
            store.registerChangeListener(first)
            store.putString("a", "1")
            assertEquals(listOf("first"), events)
            store.putString("a", "2")
            assertEquals(listOf("first", "later"), events)
            assertEquals(2L, store.observableRevision)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun daoFailurePreventsRevisionAndListenerButListenerFailureFollowsCommit() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao, observable = true)
        val failure = IllegalStateException("fixture")
        var delivered = 0
        val callback = listener { _, _ -> delivered++; throw failure }
        store.registerChangeListener(callback)
        dao.failure = failure
        assertSame(failure, runCatching { store.putString("a", "b") }.exceptionOrNull())
        assertSame(failure, runCatching { store.remove("a") }.exceptionOrNull())
        assertSame(failure, runCatching { store.reset() }.exceptionOrNull())
        assertEquals(0, delivered)
        assertEquals(0L, store.observableRevision)
        dao.failure = null
        assertSame(failure, runCatching { store.putString("a", "b") }.exceptionOrNull())
        assertEquals(1, delivered)
        assertEquals("b", dao.rows["a"]!!.string)
        assertEquals(1L, store.observableRevision)
    }

    @Test fun delegatedDefaultsAreEvaluatedOnEveryReadBeforeDaoAccess() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao)
        var selected by store.long("selected") {
            dao.calls.add("default")
            7L
        }
        assertEquals(7L, selected)
        assertEquals(listOf("default", "get:selected"), dao.calls)
        selected = 91L
        dao.calls.clear()
        assertEquals(91L, selected)
        assertEquals(listOf("default", "get:selected"), dao.calls)
        assertEquals(KeyValuePair.TYPE_LONG, dao.rows["selected"]!!.valueType)
    }

    @Test fun numericStringDelegatesPreserveFallbackAndRawEncoding() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao)
        var normal by store.stringToInt("normal") { 17 }
        var optional by store.stringToIntIfExists("optional") { 23 }
        var wide by store.stringToLong("wide") { 31L }
        assertEquals(17, normal)
        assertEquals(23, optional)
        assertEquals(31L, wide)
        store.putString("normal", "2147483648")
        store.putString("wide", "9223372036854775808")
        assertEquals(17, normal)
        assertEquals(31L, wide)
        normal = -1
        optional = 0
        wide = Long.MIN_VALUE
        assertEquals("-1", dao.rows["normal"]!!.string)
        assertEquals("", dao.rows["optional"]!!.string)
        assertEquals(Long.MIN_VALUE.toString(), dao.rows["wide"]!!.string)
        assertEquals(23, optional)
        optional = 42
        assertEquals("42", dao.rows["optional"]!!.string)
        assertEquals(42, optional)
        optional = -5
        assertEquals("", dao.rows["optional"]!!.string)
    }

    @Test fun typedDelegatesKeepLegacyIntReadAndModernLongWrite() {
        val dao = FakeDao()
        val store = RoomPreferenceDataStore(dao)
        @Suppress("DEPRECATION")
        val old = KeyValuePair("count").put(-123)
        dao.rows["count"] = old
        var count by store.int("count") { 9 }
        var flag by store.boolean("flag") { true }
        var name by store.string("name") { "default" }
        assertEquals(-123, count)
        assertTrue(flag)
        assertEquals("default", name)
        count = 4
        flag = false
        name = "тест"
        assertEquals(KeyValuePair.TYPE_LONG, dao.rows["count"]!!.valueType)
        assertEquals(4L, dao.rows["count"]!!.long!!)
        assertFalse(flag)
        assertEquals("тест", name)
        store.putString("count", "bad-type")
        assertEquals(9, count)
    }

    @Test fun preferenceProxyNullGetterAndDefaultFailurePropagate() {
        var read = 0
        val owner = object {
            val missing by PreferenceProxy<String>("missing", { "fallback" }, { _, _ -> null }, { _, _ -> })
            val failing by PreferenceProxy("failing", { error("default failure") },
                { _: String, _: String -> read++; "value" }, { _: String, _: String -> })
        }
        assertTrue(runCatching { owner.missing }.exceptionOrNull() is NullPointerException)
        assertEquals("default failure", runCatching { owner.failing }.exceptionOrNull()?.message)
        assertEquals(0, read)
    }
}
