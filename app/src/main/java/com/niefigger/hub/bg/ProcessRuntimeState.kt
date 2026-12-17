package com.niefigger.hub.bg

/**
 * Non-persistent state owned by this Android process.
 * The main and :bg processes have independent instances; Binder remains the
 * transport for service state. Service references are owned by :bg, and the
 * connection-test flag by main. Existing callers retain their threading rules.
 */
internal object ProcessRuntimeState {
    @Volatile
    var serviceState = BaseService.State.Idle

    @Volatile
    var vpnService: VpnService? = null
    var baseService: BaseService.Interface? = null

    var runningTest = false
}
