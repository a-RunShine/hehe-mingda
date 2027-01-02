package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.MinuteRange
import org.junit.Assert.*
import org.junit.Test

class SeatLinkedSlotsTest {
    @Test fun rangesIncludeBothEndpointsAndAllowReverse() {
        val allowed = SeatLinkedSlots.starts(0, null)
        assertEquals(MinuteRange(630, 870), SeatLinkedSlots.select(630, 840, allowed))
        assertEquals(MinuteRange(630, 870), SeatLinkedSlots.select(840, 630, allowed))
        assertEquals(MinuteRange(630, 660), SeatLinkedSlots.select(630, 630, allowed))
    }

    @Test fun closingTimeIsNotCopiedFromPrototype() {
        assertEquals(MinuteRange(1320, 1350), SeatLinkedSlots.select(1320, 1320, SeatLinkedSlots.starts(0, null)))
        val early = SeatLinkedSlots.starts(0, listOf(MinuteRange(480, 1320)))
        assertFalse(1320 in early)
        assertNull(SeatLinkedSlots.select(1320, 1320, early))
    }

    @Test fun cannotChoosePastSlotsOrBridgeExistingBooking() {
        val slots = SeatLinkedSlots.starts(601, listOf(MinuteRange(600, 660), MinuteRange(720, 780)))
        assertFalse(600 in slots)
        assertEquals(listOf(630, 720, 750), slots)
        assertNull(SeatLinkedSlots.select(630, 750, slots))
        assertEquals(MinuteRange(720, 780), SeatLinkedSlots.select(750, 720, slots))
    }
    @Test fun publishedEmptyAgendaWindowDoesNotReopenTheWholeDay() {
        assertTrue(SeatLinkedSlots.starts(0, emptyList()).isEmpty())
        assertTrue(SeatLinkedSlots.starts(1350, null).isEmpty())
        val remaining = SeatLinkedSlots.starts(1319, null)
        assertEquals(listOf(1320), remaining)
        assertNull(SeatLinkedSlots.select(1320, 1350, remaining))
    }

    @Test fun nonTileEndpointCannotSneakIntoAnOtherwiseValidRange() {
        val allowed = SeatLinkedSlots.starts(0, null)
        assertNull(SeatLinkedSlots.select(630, 650, allowed))
        assertNull(SeatLinkedSlots.select(650, 630, allowed))
    }
    @Test fun pickerProducesSingleThenReverseIntervalAndResetsAnchor() {
        val slots = SeatLinkedSlots.starts(0, null)
        val selection = SeatTimeSelection()
        assertEquals(MinuteRange(840, 870), selection.pick(840, slots))
        assertEquals("再点一格，或确认这半小时" to false, selection.hint(false))
        assertEquals(MinuteRange(630, 870), selection.pick(630, slots))
        assertEquals("点两格选连续时段" to false, selection.hint(false))
        assertEquals(MinuteRange(630, 660), selection.pick(630, slots))
    }

    @Test fun crossingAnUnavailableIntervalRestartsAtSafeHalfHourAndWarns() {
        val slots = SeatLinkedSlots.starts(0, listOf(MinuteRange(600, 660), MinuteRange(720, 780)))
        val selection = SeatTimeSelection()
        assertEquals(MinuteRange(630, 660), selection.pick(630, slots))
        assertNull(selection.pick(690, slots))
        assertEquals(MinuteRange(750, 780), selection.pick(750, slots))
        assertTrue(selection.hint(false).second)
        assertEquals(MinuteRange(720, 780), selection.pick(720, slots))
        assertFalse(selection.hint(false).second)
        assertTrue(selection.hint(true).second)
    }

    @Test fun aChangedAvailabilitySnapshotClearsTheOldAnchor() {
        val selection = SeatTimeSelection()
        val initial = SeatLinkedSlots.starts(0, null)
        assertEquals(MinuteRange(630, 660), selection.pick(630, initial))
        val next = SeatLinkedSlots.starts(640, null)
        selection.syncAvailable(next)
        assertEquals("点两格选连续时段" to false, selection.hint(false))
        assertNull(selection.pick(630, next))
        assertEquals(MinuteRange(720, 750), selection.pick(720, next))
    }
}
