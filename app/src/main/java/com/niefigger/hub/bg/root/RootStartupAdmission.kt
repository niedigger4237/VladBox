package com.niefigger.hub.bg.root

import com.niefigger.hub.bg.root.RootDaemon.Mode
import com.niefigger.hub.database.DataStore
import java.io.File

/** Read-only startup admission; no process or runtime ownership changes. */
internal fun validateRootApkLibraries(mode: Mode, libDir: () -> String): String? {
    // Validate APK files, not copies under /data/adb which the app UID cannot stat.
    if (!File(libDir(), "libasteriskd.so").isFile) return "libasteriskd.so is not part of this build"
    if (mode == Mode.TUN2SOCKS && !File(libDir(), "libhevtun.so").isFile) return "libhevtun.so (hev-socks5-tunnel) is not part of this build"
    if (mode == Mode.BPF2SOCKS && !File(libDir(), "libbpf2socks.so").isFile) return "libbpf2socks.so is not part of this build"
    return null
}

internal fun rootPortConflict(mode: Mode): String? {
    val ports = mutableListOf("local proxy" to DataStore.mixedPort)
    when (mode) {
        Mode.TPROXY -> ports += "tproxy" to DataStore.rootTproxyPort
        Mode.TUN2SOCKS -> ports += "socks5" to DataStore.socksPort
        Mode.BPF2SOCKS -> { ports += "socks5" to DataStore.socksPort; ports += "bpf2socks" to DataStore.bpfBridgePort }
        else -> {}
    }
    for (i in ports.indices) for (j in i + 1 until ports.size) {
        if (ports[i].second == ports[j].second) return "Port ${ports[i].second} is used by both ${ports[i].first} and ${ports[j].first}: change it in Settings → Local proxy"
    }
    return null
}
