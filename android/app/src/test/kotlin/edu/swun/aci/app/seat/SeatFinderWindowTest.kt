package edu.swun.aci.app.seat
import edu.swun.aci.app.ui.seat.FinderWindow
import org.junit.Assert.*
import org.junit.Test
class SeatFinderWindowTest {
    @Test fun nowDoesNotOfferAnEarlierSlotAfterClosing() {
        assertNull(FinderWindow.defaultEnd(22 * 60 + 31))
        assertNull(FinderWindow.defaultEnd(22 * 60 + 1))
        assertEquals(22 * 60 + 30, FinderWindow.defaultEnd(22 * 60))
    }
    @Test fun defaultEndIsFourHoursFromNextGridOrClosing() {
        assertEquals(14 * 60 + 30, FinderWindow.defaultEnd(10 * 60 + 4))
        assertEquals(22 * 60 + 30, FinderWindow.defaultEnd(21 * 60 + 4))
    }
}
