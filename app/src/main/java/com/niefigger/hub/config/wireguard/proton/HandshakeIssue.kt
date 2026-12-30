package com.niefigger.hub.config.wireguard.proton

import androidx.core.content.ContextCompat
import com.niefigger.hub.R
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics.Code
import com.niefigger.hub.util.android.app
import java.util.concurrent.CancellationException

/** Safe at UI, storage and service boundaries. Never retain input or a parser exception. */
internal class HandshakeIssue(val code: Code) : IllegalArgumentException(code.name) {
    override fun getLocalizedMessage(): String =
        runCatching { ContextCompat.getString(app, messageId(code)) }.getOrDefault(code.name)

    companion object {
        fun messageId(code: Code): Int = when (code) {
            Code.HD_DNS -> R.string.hd_dns
            Code.HD_PEER -> R.string.hd_peer
            Code.HD_TRANSPORT -> R.string.hd_transport
            Code.HD_IMPORT -> R.string.hd_import
            Code.HD_GROUP -> R.string.hd_group
            Code.HD_CORE -> R.string.hd_core
            Code.HD_RUNTIME -> R.string.hd_runtime
            Code.HD_VPN -> R.string.hd_vpn
            Code.HD_CAPTURE -> R.string.hd_capture
            Code.HD_ROUTING -> R.string.hd_routing
            else -> R.string.hd_structure
        }

        inline fun <T> checked(code: Code, block: () -> T): T = try {
            block()
        } catch (e: CancellationException) { throw e }
        catch (e: HandshakeIssue) { throw e }
        catch (_: Exception) { throw HandshakeIssue(code) }
    }
}
