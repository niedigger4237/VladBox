package com.niefigger.hub.bg

/** Admission only. The session owner retains generation updates, native refresh and restart. */
internal object VpnNetworkRefreshPolicy {
    // Preserve the original short-circuit order of profile and settings reads.
    inline fun invalidateDiskScope(
        configProfile: Boolean, rawConfig: () -> Boolean, ordinaryVpn: Boolean,
        storage: () -> String?,
    ): Boolean =
        !configProfile && !rawConfig() && ordinaryVpn && storage() == "persistent"

    inline fun persistentCacheRequested(
        storage: String?, rawConfig: () -> Boolean, configProfile: () -> Boolean,
    ): Boolean =
        storage == "persistent" && !rawConfig() && !configProfile()

    inline fun canRefreshInPlace(
        enabled: Boolean, persistentCacheRequested: Boolean,
        rawConfig: () -> Boolean, noExternalChains: () -> Boolean,
    ): Boolean =
        enabled && !persistentCacheRequested && !rawConfig() && noExternalChains()
}
