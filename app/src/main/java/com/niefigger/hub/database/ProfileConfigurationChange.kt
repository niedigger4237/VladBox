package com.niefigger.hub.database

/** Configuration-change detection independent of profile persistence and notifications. */
internal object ProfileConfigurationChange {
    fun configurationChanged(old: ProxyEntity?, updated: ProxyEntity): Boolean =
        old == null || old.groupId != updated.groupId || old.type != updated.type ||
            old.displayName() != updated.displayName() || old.requireBean() != updated.requireBean()
}
