package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonObject

/** Only explicit terminal status is actionable. An idle/paused supervisor
 * remains owned by native service-control policy. */
internal enum class RootHealth {
    RUNNING, ABSENT, FAILED, INACTIVE, TRANSITIONING, UNKNOWN,
    // Append to preserve existing binder snapshot ordinals.
    CYCLE_FAILED;

    fun forObserver(serviceControlArmed: Boolean): RootHealth =
        if (this == CYCLE_FAILED && !serviceControlArmed) FAILED else this

    companion object {
        // A not-yet-ready native control socket may explicitly return
        // "snapshot": null. Gson's getAsJsonObject(key) throws on JsonNull.
        fun snapshot(result: JsonObject?): JsonObject? =
            result?.get("snapshot")?.takeIf { it.isJsonObject }?.asJsonObject

        fun snapshotPhase(result: JsonObject?): String? =
            snapshot(result)?.get("phase")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

        fun parse(result: JsonObject?, owner: String, expectedPid: Int? = null,
                  expectedMode: String? = null): RootHealth = runCatching {
            if (result == null) return UNKNOWN
            when (result.get("code")?.asString) {
                "not_running" -> ABSENT
                "ok" -> {
                    val snapshot = snapshot(result) ?: return UNKNOWN
                    val pid = snapshot.get("supervisorPid")
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                        ?.asString?.toIntOrNull() ?: return UNKNOWN
                    if (snapshot.get("owner")?.asString != owner || pid <= 0 ||
                        (expectedPid != null && pid != expectedPid) ||
                        (expectedMode != null && snapshot.get("mode")?.asString != expectedMode)) return UNKNOWN
                    when (snapshot.get("phase")?.asString) {
                        "running" -> RUNNING
                        "failed" -> FAILED
                        "paused" -> INACTIVE
                        "stopped" -> {
                            // Native failure telemetry survives verified cleanup.
                            val error = snapshot.get("error")
                            when {
                                error == null || error.isJsonNull -> INACTIVE
                                !error.isJsonObject -> UNKNOWN
                                else -> {
                                    val detail = error.asJsonObject
                                    val valid = listOf("code", "component", "message").all { key ->
                                        detail.get(key)?.let {
                                            it.isJsonPrimitive && it.asJsonPrimitive.isString &&
                                                it.asString.isNotBlank()
                                        } == true
                                    }
                                    if (valid) CYCLE_FAILED else UNKNOWN
                                }
                            }
                        }
                        "validating", "acquiring", "starting", "applying-rules", "stopping" -> TRANSITIONING
                        else -> UNKNOWN
                    }
                }
                else -> UNKNOWN
            }
        }.getOrDefault(UNKNOWN)
    }
}

/** A failed supervisor may disappear during its own cleanup. Count FAILED
 * followed by ABSENT as confirmation, but reset on ambiguous status. */
internal class RootHealthConfirmation {
    private var consecutive = 0
    fun observe(state: RootHealth): Boolean {
        consecutive = if (state == RootHealth.ABSENT || state == RootHealth.FAILED)
            (consecutive + 1).coerceAtMost(2) else 0
        return consecutive >= 2
    }
    fun reset() { consecutive = 0 }
}
