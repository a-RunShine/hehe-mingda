package edu.swun.aci.seat

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SeatArrivalPolicyTest {
    private val day = LocalDate.of(2026, 12, 29)
    private val now = day.atTime(14, 0)
    private val north = SeatAreas.ALL.first { it.id == "north-2f-arc" }
    private val south = SeatAreas.ALL.first { it.id == "south-2f-b" }
    private val corridor = SeatAreas.BRIDGE_AREA

    private fun segment(area: SeatArea = north, seat: String = "072", id: String? = "fake-reservation",
                        state: SegmentStatus = SegmentStatus.RESERVED, start: Int = 840) =
        ReservationSegment(day, area.room, seat, start, start + 120, reserveId = id, status = state)

    private fun targets(vararg segments: ReservationSegment, time: java.time.LocalDateTime = now) =
        SeatArrivalPolicy.targets(SeatAttendancePlanner.groups(segments.toList()), time)

    @Test fun correctHallNotEntireCampus() {
        assertEquals(LibraryArrivalZone.NORTH, targets(segment()).single().zone)
        assertEquals(LibraryArrivalZone.SOUTH, targets(segment(south)).single().zone)
        assertEquals(LibraryArrivalZone.CORRIDOR, targets(segment(corridor)).single().zone)
        assertNull(LibraryArrivalZone.forRoom(-1))
    }

    @Test fun onlyConfirmedIdentifiedReservationsInReferenceWindow() {
        assertTrue(targets(segment(id = null)).isEmpty())
        assertTrue(targets(segment(state = SegmentStatus.PLANNED)).isEmpty())
        assertTrue(targets(segment(state = SegmentStatus.CANCELLED)).isEmpty())
        assertTrue(targets(segment(), time = now.minusMinutes(21)).isEmpty())
        assertTrue(targets(segment(), time = now.plusMinutes(20)).isEmpty())
        assertEquals(now.plusMinutes(20), targets(segment(), time = now.minusMinutes(20)).single().expiresAt)
    }

    @Test fun neverNotifyAlreadyConfirmedOrCancelledAndDoNotGuessAmbiguousHall() {
        val group = SeatAttendancePlanner.groups(listOf(segment())).single()
        assertTrue(SeatArrivalPolicy.targets(listOf(group.copy(checkInStatus = CheckInStatus.CHECKED_IN)), now).isEmpty())
        assertTrue(SeatArrivalPolicy.targets(listOf(group.copy(checkInStatus = CheckInStatus.CHECK_IN_FAILED)), now).isEmpty())
        assertTrue(SeatArrivalPolicy.targets(listOf(group.copy(checkOutStatus = CheckOutStatus.CHECKED_OUT)), now).isEmpty())
        assertTrue(targets(segment(), segment(seat = "073", id = "different")).isEmpty())
        assertEquals(2, targets(segment(), segment(south)).size)
    }

    @Test fun waitingForOfficialActionStillCanReceiveArrivalReminder() {
        val group = SeatAttendancePlanner.groups(listOf(segment())).single()
        for (state in listOf(CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN,
            CheckInStatus.CHECKED_IN_UNVERIFIED)) {
            assertEquals(1, SeatArrivalPolicy.targets(listOf(group.copy(checkInStatus = state)), now).size)
        }
        assertNotEquals(targets(segment()).single().identity, targets(segment(id = "different")).single().identity)
    }
}
