package com.niefigger.hub.ui.navigation

import org.junit.Assert.*
import org.junit.Test

class MainNavigationPresentationTest {
    @Test fun configurationAlwaysShowsBar() {
        assertTrue(MainNavigationPresentation.showBottomBar(true, false, false))
        assertTrue(MainNavigationPresentation.showBottomBar(true, false, true))
    }

    @Test fun dashboardAlwaysHidesBar() {
        assertFalse(MainNavigationPresentation.showBottomBar(false, true, true))
        assertFalse(MainNavigationPresentation.showBottomBar(false, true, false))
    }

    @Test fun otherDestinationsFollowPreference() {
        assertTrue(MainNavigationPresentation.showBottomBar(false, false, true))
        assertFalse(MainNavigationPresentation.showBottomBar(false, false, false))
    }
}
