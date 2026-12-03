package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonParser

/** Keep optional general observation separate from legacy WG recovery admission. */
internal object RootUnderlayAdmission {
    data class Observation(val wireGuardRecovery: Boolean, val generalRescan: Boolean) {
        val enabled: Boolean get() = wireGuardRecovery || generalRescan

        // Other transports may only request a shared interface rescan.
        fun sameInterfaceHint(change: RootUnderlayIdentity.Change): String? =
            if (wireGuardRecovery) change.sameInterfaceName else null
    }

    /** Only the exact owned boot supervisor path determines its paired config. */
    fun bootCorePath(daemon: String, bootDaemon: String, runtimeDaemon: String,
                     bootCore: String, runtimeCore: String): String? = when (daemon) {
        bootDaemon -> bootCore
        runtimeDaemon -> runtimeCore
        else -> null
    }

    /** Called on the configuration passed to the successfully launched bundled
     * core, not on a preference or an untrusted raw configuration. */
    fun generalRescan(config: String, expectedSecret: String): Boolean = runCatching {
        val root = JsonParser.parseString(config).asJsonObject
        val autoDetect = root.getAsJsonObject("route").get("auto_detect_interface")
        val controller = root.getAsJsonObject("experimental").getAsJsonObject("clash_api")
        autoDetect.isJsonPrimitive && autoDetect.asJsonPrimitive.isBoolean && autoDetect.asBoolean &&
            controller.get("external_controller")?.asString == "127.0.0.1:9090" &&
            expectedSecret.isNotEmpty() && controller.get("secret")?.asString == expectedSecret
    }.getOrDefault(false)
}
