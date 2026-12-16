package com.niefigger.hub.config.wireguard.proton

import com.niefigger.hub.generator.warp.MasqueAccount
import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.generator.warp.WarpApi

/** Enrollment is explicit, once per new account, never on reconnect.
 * Existing accounts can be reused without network registration. */
internal object ProtonMasquePreparation {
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
