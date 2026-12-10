package com.niefigger.hub.ui.qr

import com.niefigger.hub.R
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.v2ray.XrayJsonImport
import com.niefigger.hub.group.RawUpdater

/** Camera and gallery share the managed profile import path. Parsing must
 * complete before any database mutation, including chain ID allocation. */
internal object QrImportPayload {
    data class Parsed(
        val beans: List<AbstractBean>,
        val chains: List<XrayJsonImport.ImportedChain>,
        val managed: Boolean
    ) {
        val count: Int get() = beans.size + chains.size
    }

    suspend fun parse(text: String): Parsed {
        val chains = mutableListOf<XrayJsonImport.ImportedChain>()
        var xray = false
        val beans = RawUpdater.parseRaw(text, onXrayChains = { chains.addAll(it) },
            onXrayProfiles = { xray = true }).orEmpty()
        if (beans.isEmpty()) throw QrFailure(R.string.qr_no_supported_profiles, "QR contains no supported profiles")
        return Parsed(beans, chains.toList(), xray || chains.isNotEmpty())
    }
}
