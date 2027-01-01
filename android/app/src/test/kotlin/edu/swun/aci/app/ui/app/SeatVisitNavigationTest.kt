package edu.swun.aci.app.ui.app

import edu.swun.aci.app.ui.seat.FinderPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SeatVisitNavigationTest {
    @Test fun reopenReceiptsMidExitStartsANewVisitWithoutMovingItsFrame() {
        val navigator = SecondaryNavigator()
        navigator.openSeat(fromHome = true, showReservations = true)
        val frame = checkNotNull(navigator.target)
        val first = checkNotNull(navigator.seatNavigationFor(frame))
        assertEquals(FinderPanel.RECEIPT, first.panel)
        navigator.advance(1_000f)
        first.panel = null // User closes the receipt sheet.
        navigator.pop()
        assertNull(navigator.target)
        navigator.advance(32f)
        assertTrue(navigator.scene.animating)
        assertSame(first, navigator.seatNavigationFor(frame)) // keep exiting visuals intact
        val onScreen = navigator.scene.pages.single()
        navigator.openSeat(fromHome = true, showReservations = true)
        assertEquals(frame, navigator.target)
        assertEquals(onScreen, navigator.scene.pages.single())
        val reopened = checkNotNull(navigator.seatNavigationFor(frame))
        assertNotSame(first, reopened)
        assertEquals(FinderPanel.RECEIPT, reopened.panel)
        assertFalse(reopened.mapExpanded)
        navigator.clear()
        assertNull(navigator.seatNavigationFor(frame))
    }

    @Test fun cancelledBackAndDescendantReturnKeepTheOriginalWorkspaceUntilItExits() {
        val navigator = SecondaryNavigator()
        navigator.open(MeSub.SEAT)
        val frame = checkNotNull(navigator.target)
        val original = checkNotNull(navigator.seatNavigationFor(frame))
        original.openMap()
        navigator.advance(1_000f)
        navigator.drag(0.4f)
        navigator.cancelDrag()
        navigator.advance(1_000f)
        assertSame(original, navigator.seatNavigationFor(frame))
        assertTrue(original.mapExpanded)
        navigator.push(MeSub.INSIGHT)
        navigator.advance(1_000f)
        navigator.pop()
        assertSame(original, navigator.seatNavigationFor(frame))
        navigator.advance(1_000f)
        assertTrue(original.mapExpanded)
        navigator.pop()
        navigator.advance(1_000f)
        assertNull(navigator.seatNavigationFor(frame))
    }
}
