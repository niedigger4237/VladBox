package com.niefigger.hub.bg

import libcore.Libcore

/** resets the connections of whichever core runs the current profile */
internal fun resetCoreConnections() {
    val proxy = ProcessRuntimeState.baseService?.data?.proxy
    if (proxy != null && proxy.isBoxInitialized()) proxy.box.resetConnections()
    else Libcore.resetAllConnections(true)
}
