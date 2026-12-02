package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonObject
import java.io.File

/** Cheap startup preflight for managed local files, after custom JSON merge.
 * Leave external paths and full content validation to the chosen core. */
internal object ManagedSrsReferences {
    fun check(config: JsonObject, directory: File) {
        val route = config.get("route")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        val sets = route.get("rule_set")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
        val base = directory.absoluteFile
        for (entry in sets) {
            if (!entry.isJsonObject) continue
            val node = entry.asJsonObject
            if (node.get("type")?.asString != "local") continue
            val path = node.get("path")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: continue
            val file = File(path)
            if (!file.isAbsolute || file.parentFile != base || !file.extension.equals("srs", true)) continue
            val tag = node.get("tag")?.takeIf { it.isJsonPrimitive }?.asString ?: file.name
            require(file.canonicalFile == file.absoluteFile && file.isFile && file.canRead() &&
                file.length() >= 5) { "Missing or unreadable local SRS: $tag (${file.name})" }
            val valid = file.inputStream().buffered().use {
                it.read() == 83 && it.read() == 82 && it.read() == 83 && it.read() in 1..5
            }
            require(valid) { "Invalid or unsupported local SRS: $tag (${file.name})" }
        }
    }
}
