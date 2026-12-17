package com.niefigger.hub.ui.navigation

/** Navigation decisions never write profile, service or generator state. */
internal object HubBackPolicy {
    enum class Action { CLOSE_DRAWER, SETTINGS_HOME, WAIT_FOR_NAVIGATION, RETURN_TO_ORIGIN, CONFIGURATION, SYSTEM }
    fun resolve(drawerVisible: Boolean, settingsNested: Boolean, pending: Boolean,
                hasLogOrigin: Boolean, configuration: Boolean): Action = when {
        drawerVisible -> Action.CLOSE_DRAWER
        pending -> Action.WAIT_FOR_NAVIGATION
        settingsNested -> Action.SETTINGS_HOME
        hasLogOrigin -> Action.RETURN_TO_ORIGIN
        configuration -> Action.SYSTEM
        else -> Action.CONFIGURATION
    }
}
