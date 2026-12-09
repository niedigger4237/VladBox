package com.niefigger.hub.ui

/** Destination-specific bottom bar policy, independent of previous screens. */
internal object MainNavigationPresentation {
    fun showBottomBar(configuration: Boolean, dashboard: Boolean, preference: Boolean): Boolean =
        configuration || (!dashboard && preference)
}
