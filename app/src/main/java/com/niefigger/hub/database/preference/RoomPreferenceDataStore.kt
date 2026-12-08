package com.niefigger.hub.database.preference

import androidx.preference.PreferenceDataStore

@Suppress("MemberVisibilityCanBePrivate", "unused")
open class RoomPreferenceDataStore(private val kvPairDao: KeyValuePair.Dao, private val observable: Boolean = false) :
    PreferenceDataStore() {

    fun getBoolean(key: String) = observed { kvPairDao[key]?.boolean }
    fun getFloat(key: String) = observed { kvPairDao[key]?.float }
    fun getInt(key: String) = observed { kvPairDao[key]?.long?.toInt() }
    fun getLong(key: String) = observed { kvPairDao[key]?.long }
    fun getString(key: String) = observed { kvPairDao[key]?.string }
    fun getStringSet(key: String) = observed { kvPairDao[key]?.stringSet }
    private val observers = PreferenceStoreObservers(observable)

    val observableRevision: Long get() = observers.observableRevision

    private inline fun <T> observed(read: () -> T): T {
        observers.observeRead()
        return read()
    }

    private fun invalidate() = observers.invalidate()

    fun reset() = kvPairDao.reset().also { invalidate() }

    override fun getBoolean(key: String, defValue: Boolean) = getBoolean(key) ?: defValue
    override fun getFloat(key: String, defValue: Float) = getFloat(key) ?: defValue
    override fun getInt(key: String, defValue: Int) = getInt(key) ?: defValue
    override fun getLong(key: String, defValue: Long) = getLong(key) ?: defValue
    override fun getString(key: String, defValue: String?) = getString(key) ?: defValue
    override fun getStringSet(key: String, defValue: MutableSet<String>?) =
        getStringSet(key) ?: defValue

    fun putBoolean(key: String, value: Boolean?) =
        if (value == null) remove(key) else putBoolean(key, value)

    fun putFloat(key: String, value: Float?) =
        if (value == null) remove(key) else putFloat(key, value)

    fun putInt(key: String, value: Int?) =
        if (value == null) remove(key) else putLong(key, value.toLong())

    fun putLong(key: String, value: Long?) = if (value == null) remove(key) else putLong(key, value)
    override fun putBoolean(key: String, value: Boolean) {
        kvPairDao.put(KeyValuePair(key).put(value))
        fireChangeListener(key)
    }

    override fun putFloat(key: String, value: Float) {
        kvPairDao.put(KeyValuePair(key).put(value))
        fireChangeListener(key)
    }

    override fun putInt(key: String, value: Int) {
        kvPairDao.put(KeyValuePair(key).put(value.toLong()))
        fireChangeListener(key)
    }

    override fun putLong(key: String, value: Long) {
        kvPairDao.put(KeyValuePair(key).put(value))
        fireChangeListener(key)
    }

    override fun putString(key: String, value: String?) = if (value == null) remove(key) else {
        kvPairDao.put(KeyValuePair(key).put(value))
        fireChangeListener(key)
    }

    override fun putStringSet(key: String, values: MutableSet<String>?) =
        if (values == null) remove(key) else {
            kvPairDao.put(KeyValuePair(key).put(values))
            fireChangeListener(key)
        }

    fun remove(key: String) {
        kvPairDao.delete(key)
        fireChangeListener(key)
    }

    private fun fireChangeListener(key: String) = observers.fireChangeListener(this, key)

    fun registerChangeListener(listener: OnPreferenceDataStoreChangeListener) =
        observers.registerChangeListener(listener)

    fun unregisterChangeListener(listener: OnPreferenceDataStoreChangeListener) =
        observers.unregisterChangeListener(listener)
}
