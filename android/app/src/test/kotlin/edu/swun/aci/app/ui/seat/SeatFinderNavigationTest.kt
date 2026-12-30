package edu.swun.aci.app.ui.seat

import org.junit.Assert.*
import org.junit.Test

class SeatFinderNavigationTest {
    @Test fun baseBackBelongsToOuterNavigatorButExpandedMapReturnsLocally() {
        val nav = SeatFinderNavigation()
        assertFalse(nav.backFromMap())
        nav.openMap()
        assertTrue(nav.mapExpanded)
        assertTrue(nav.backFromMap())
        assertFalse(nav.mapExpanded)
        assertNull(nav.panel)
        assertFalse(nav.backFromMap())
    }

    @Test fun locateFromResultsRestoresResultsNotAnUnrelatedLandingPage() {
        val nav = SeatFinderNavigation()
        nav.panel = FinderPanel.RESULTS
        nav.openMap()
        assertNull(nav.panel)
        assertTrue(nav.backFromMap())
        assertEquals(FinderPanel.RESULTS, nav.panel)
    }

    @Test fun searchWithinMapIsDismissedFirstAndRelocatingDoesNotNestAnotherMap() {
        val nav = SeatFinderNavigation()
        nav.panel = FinderPanel.RESULTS
        nav.openMap()
        nav.panel = FinderPanel.SEARCH
        assertFalse(nav.backFromMap())
        assertTrue(nav.mapExpanded)
        nav.panel = null // The search sheet handles its own Back.
        nav.panel = FinderPanel.SEARCH
        nav.openMap() // Choosing a new seat on the same map.
        assertTrue(nav.backFromMap())
        assertEquals(FinderPanel.RESULTS, nav.panel)
    }

    @Test fun switchingToAnUnrelatedFlowDiscardsTheOldReturnTarget() {
        val nav = SeatFinderNavigation()
        nav.panel = FinderPanel.SEARCH
        nav.openMap()
        nav.resetMap()
        nav.openMap()
        assertTrue(nav.backFromMap())
        assertNull(nav.panel)
    }
}
