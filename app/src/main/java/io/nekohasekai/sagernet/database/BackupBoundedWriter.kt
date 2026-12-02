package io.nekohasekai.sagernet.database

import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.Writer

/** Limit generated backups using the same character budget as import. */
internal class BackupBoundedWriter(private val delegate: Writer, private val limit: Int) : Writer() {
    private var written = 0
    override fun write(cbuf: CharArray, off: Int, len: Int) {
        require(len <= limit - written) { "Backup exceeds supported size" }
        delegate.write(cbuf, off, len)
        written += len
    }
    override fun flush() = delegate.flush()
    override fun close() = delegate.close()
}

internal object BackupJson {
    fun write(writer: JsonWriter, value: Any?) {
        when (value) {
            null, JSONObject.NULL -> writer.nullValue()
            is JSONObject -> {
                writer.beginObject()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    writer.name(key)
                    write(writer, value.get(key))
                }
                writer.endObject()
            }
            is JSONArray -> {
                writer.beginArray()
                for (i in 0 until value.length()) write(writer, value.get(i))
                writer.endArray()
            }
            is Boolean -> writer.value(value)
            is Number -> writer.value(value)
            is String -> writer.value(value)
            else -> error("Unsupported backup JSON value")
        }
    }
}
