package com.niefigger.hub.database

import android.database.Cursor
import java.security.MessageDigest

/** Session local. Only a successful full resolution may populate this cache.
 * Both the stamp and full resolution must read the same Room transaction. */
internal class SelectionValidation {
    private data class Verified(val expected: String, val stamp: ByteArray)
    private val verified = mutableMapOf<Long, Verified>()

    @Synchronized
    fun matches(id: Long, expected: String, stamp: ByteArray, resolve: () -> String): Boolean {
        val previous = verified[id]
        if (previous != null && previous.expected == expected && previous.stamp.contentEquals(stamp)) return true
        verified.remove(id)
        if (resolve() != expected) return false
        verified[id] = Verified(expected, stamp.copyOf())
        return true
    }
}

/** Hash native SQLite values without decoding beans, validating TLS or rebuilding plans.
 * Include types and lengths to distinguish null, empty and adjacent fields. */
internal fun Cursor.selectionStamp(digest: MessageDigest) {
    use {
        require(moveToFirst())
        do {
            for (i in 0 until columnCount) {
                val type = getType(i)
                digest.update(type.toByte())
                val bytes = when (type) {
                    Cursor.FIELD_TYPE_NULL -> continue
                    Cursor.FIELD_TYPE_BLOB -> getBlob(i)
                    Cursor.FIELD_TYPE_INTEGER, Cursor.FIELD_TYPE_STRING -> getString(i).toByteArray()
                    else -> error("Unexpected selection field")
                }
                for (shift in 24 downTo 0 step 8) digest.update((bytes.size ushr shift).toByte())
                digest.update(bytes)
            }
        } while (moveToNext())
    }
}
