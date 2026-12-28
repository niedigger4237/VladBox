package com.niefigger.hub.bg

import com.niefigger.hub.bg.core.LibcoreBox
import com.niefigger.hub.bg.core.SessionDiagnosticItem
import com.niefigger.hub.bg.core.SessionDiagnosticSnapshot
import com.niefigger.hub.bg.core.SessionDiagnostics
import com.niefigger.hub.bg.proto.RootProxyInstance

/** Called on service Main, serialized with the service lifecycle. */
internal fun readLocalSessionDiagnostics(data: BaseService.Data?, sessionId: Long): String {
    fun unavailable() = SessionDiagnostics.encode(SessionDiagnostics.unavailable())
    if (data == null || sessionId <= 0 || data.selectorSessionId != sessionId || !data.state.connected)
        return unavailable()
    val proxy = data.proxy ?: return unavailable()
    if (proxy is RootProxyInstance)
        return SessionDiagnostics.encode(SessionDiagnosticSnapshot("root_unsupported"))
    if (!proxy.isInitialized()) return unavailable()
    val raw = (proxy.box as? LibcoreBox)?.raw ?: return unavailable()
    val snapshot = SessionDiagnostics.collect(
        proxy.config.config,
        masque = { tag ->
            val s = raw.getNFMasqueSessionStatus(tag)
            SessionDiagnosticItem("masque", s.getState(), s.getHTTPMajor(), s.getConsecutiveSetupFailures())
        },
        wireGuard = { tag ->
            val s = raw.getNFWireGuardSessionStatus(tag)
            SessionDiagnosticItem("wireguard", s.getStatus(), transportReady = s.getTransportReady(),
                deviceState = s.getDeviceState(), peers = s.getPeerCount(), none = s.getNone(),
                handshaking = s.getHandshaking(), established = s.getEstablished(),
                expired = s.getExpired(), unknown = s.getUnknown())
        },
    )
    if (data.selectorSessionId != sessionId || data.proxy !== proxy || !data.state.connected)
        return unavailable()
    return SessionDiagnostics.encode(snapshot)
}
