package com.niefigger.hub.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class HubBackPolicyTest {
    @Test fun drawerAndPendingNavigationTakePrecedence() {
        assertEquals(HubBackPolicy.Action.CLOSE_DRAWER, HubBackPolicy.resolve(true, true, true, true, true))
        assertEquals(HubBackPolicy.Action.WAIT_FOR_NAVIGATION, HubBackPolicy.resolve(false, true, true, true, true))
    }
    @Test fun generatorShortcutReturnsDirectlyWhileRegularSettingsReturnHome() {
        assertEquals(HubBackPolicy.Action.RETURN_TO_ORIGIN, HubBackPolicy.resolve(false, true, false, true, false))
        assertEquals(HubBackPolicy.Action.SETTINGS_HOME, HubBackPolicy.resolve(false, true, false, false, false))
        assertEquals(HubBackPolicy.Action.CONFIGURATION, HubBackPolicy.resolve(false, false, false, false, false))
    }

    @Test fun nestedSettingsAndLogOriginReturnBeforeRoot() {
        assertEquals(HubBackPolicy.Action.SETTINGS_HOME, HubBackPolicy.resolve(false, true, false, false, false))
        assertEquals(HubBackPolicy.Action.RETURN_TO_ORIGIN, HubBackPolicy.resolve(false, false, false, true, false))
        assertEquals(HubBackPolicy.Action.CONFIGURATION, HubBackPolicy.resolve(false, false, false, false, false))
        assertEquals(HubBackPolicy.Action.SYSTEM, HubBackPolicy.resolve(false, false, false, false, true))
    }
}
