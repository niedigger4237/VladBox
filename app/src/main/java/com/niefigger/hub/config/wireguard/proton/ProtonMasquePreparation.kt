package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.generator.warp.MasqueAccount
import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.generator.warp.WarpApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Enrollment is explicit, once per new account, never on reconnect.
 * Existing accounts can be reused without network registration. */
internal object ProtonMasquePreparation {
    /** In-memory account reuse. The mutex also fences cancelled registrations
     * until their transport has unwound. No automatic enrollment on reconnect. */
    class Session(private val register: suspend (WarpApi.Connection) -> MasqueAccount =
        { WarpApi.registerMasque(it) }) {
        private val mutex = Mutex()
        private var account: MasqueAccount? = null

        suspend fun prepare(proton: ProtonNativeExporter.Output,
                            settings: MasqueExporter.Settings = MasqueExporter.Settings(),
                            connection: WarpApi.Connection = WarpApi.Connection.Direct): ProtonMasqueChain.Prepared =
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                val (_, prepared) = ProtonMasquePreparation.prepare(proton, settings, connection, account) { route ->
                    register(route).also { enrolled ->
                        // Retain an acknowledged account even if rendering fails later.
                        account = enrolled
                    }
                }
                currentCoroutineContext().ensureActive()
                prepared
            }
    }

    suspend fun prepare(proton: ProtonNativeExporter.Output, settings: MasqueExporter.Settings,
                        connection: WarpApi.Connection, existing: MasqueAccount? = null,
                        register: suspend (WarpApi.Connection) -> MasqueAccount = { WarpApi.registerMasque(it) }):
        Pair<MasqueAccount, ProtonMasqueChain.Prepared> {
        require(settings.format == MasqueExporter.Format.NF_CORE)
        MasqueExporter.validate(settings)
        // Validate the inner transport before creating any external account.
        val node = org.json.JSONObject(proton.endpointJson)
        require(node.opt("type") == "wireguard" && node.optString("transport", "udp") in setOf("", "udp") &&
            node.optJSONArray("peers")?.length() == 1 && !node.has("detour") && !node.has("amnezia") &&
            node.optInt("listen_port") == 0)
        val account = existing ?: register(connection)
        val outer = MasqueExporter.render(account, settings)
        return account to ProtonMasqueChain.compose(proton, outer.text)
    }
}
