package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonObject

/** Only the successful, identity-bound reactor ACK can authorize a reload. */
internal object RootShutdownHandoff {
    private val wire = Regex("01[0-9a-f]{128}")

    fun token(result: JsonObject?, pid: Int, mode: String): String? {
        if (waiting(result, pid, mode) == null) return null
        return result?.get("message")?.asString?.substringAfterLast(':')?.takeIf(wire::matches)
    }

    fun validToken(token: String): Boolean = wire.matches(token)

    /** Shell assignment before nohup preserves the original direct executable
     * invocation. Do not insert the Android env applet between nohup and
     * the native binary: its command dispatch can mis-handle start --config.
     * The token contains only validated ASCII hex, never shell syntax. */
    fun launchEnvironment(token: String?): String {
        if (token == null) return ""
        require(validToken(token)) { "Invalid ROOT handoff token" }
        return "NF_SERVICE_HANDOFF=$token "
    }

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
        val parts = marker.asString.split(':')
        if (parts.size == 3 && !wire.matches(parts[2])) return null
        if (parts.size !in 2..3) return null
        val waiting = when (parts.take(2).joinToString(":")) {
            "nf-handoff:waiting" -> true
            "nf-handoff:running" -> false
            else -> return null
        }
        // An error recorded during cleanup must not authorize a running
        // replacement. A failed resident cycle may still inherit Waiting.
        if (!waiting && snapshot.get("error")?.isJsonNull == false) return null
        if (parts.size == 3) {
            val flags = parts[2].substring(2, 4).toInt(16)
            if (((flags and 0x40) != 0) == waiting) return null
        }
        waiting
    }.getOrNull()
}
