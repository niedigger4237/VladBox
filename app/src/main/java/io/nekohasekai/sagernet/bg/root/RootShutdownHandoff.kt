package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonObject

/** Only the successful, identity-bound reactor ACK can authorize a reload. */
internal object RootShutdownHandoff {
    fun waiting(result: JsonObject?, pid: Int, mode: String): Boolean? = runCatching {
        if (pid <= 0 || mode.isBlank() || result == null ||
            result.get("code")?.asString != "ok") return null
        val snapshot = result.getAsJsonObject("snapshot") ?: return null
        val actualPid = snapshot.get("supervisorPid") ?: return null
        if (!actualPid.isJsonPrimitive || !actualPid.asJsonPrimitive.isNumber ||
            actualPid.asString.toIntOrNull() != pid ||
            snapshot.get("owner")?.asString != "asteriskbox" ||
            snapshot.get("mode")?.asString != mode ||
            snapshot.get("phase")?.asString != "stopped") return null
        val marker = result.get("message") ?: return null
        if (!marker.isJsonPrimitive || !marker.asJsonPrimitive.isString) return null
        when (marker.asString) {
            "nf-handoff:waiting" -> true
            "nf-handoff:running" -> false
            else -> null
        }
    }.getOrNull()
}
