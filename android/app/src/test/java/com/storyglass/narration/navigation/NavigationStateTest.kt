package com.storyglass.narration.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationStateTest {
    @Test fun settingsAndInstructionsAreTransientOverBothDurableRoutes() {
        DurableRoute.entries.forEach { route ->
            val base = NavigationState(route)
            assertEquals(route, base.openOverlay(TransientOverlay.SETTINGS).durableRoute)
            assertEquals(route, base.openOverlay(TransientOverlay.INSTRUCTIONS).durableRoute)
            assertEquals(base, base.openOverlay(TransientOverlay.SETTINGS).closeOverlay())
        }
    }

    @Test fun durableTransitionClearsOverlay() {
        assertNull(NavigationState().openOverlay(TransientOverlay.SETTINGS).withDurableRoute(DurableRoute.READER).overlay)
    }
}
