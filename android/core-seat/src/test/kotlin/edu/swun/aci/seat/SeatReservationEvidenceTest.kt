package edu.swun.aci.seat

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SeatReservationEvidenceTest {
    private val day = LocalDate.of(2026, 12, 31)
    private val segment = ReservationSegment(day, SeatRooms.NAN_GUAN_2F_B, "080", 960, 1200)
    private val active = SeatReservationRecord("new", "80", 960, 1200, day, SeatReservationRecord.STATUS_PENDING,
        segment.room.id)
    private val old = active.copy(reserveId = "old", status = SeatReservationRecord.STATUS_CANCELLED)
    private fun prove(vararg rows: SeatReservationRecord, expectedId: String? = null) =
        SeatReservationsResult.Success(day, rows.toList()).evidenceFor(day, segment.copy(reserveId = expectedId))

    @Test fun oldCancelledRecordNeverConfirmsOrRetriesTheNewAttemptAlone() {
        for (status in listOf(SeatReservationRecord.STATUS_CANCELLED, SeatReservationRecord.STATUS_FINISHED)) {
            assertEquals(SeatReservationEvidence.Unknown, prove(old.copy(status = status)))
            assertEquals(SeatReservationEvidence.Unknown, prove(old.copy(status = status), expectedId = "new"))
        }
        assertEquals(SeatReservationEvidence.Found(active), prove(old, active))
        assertEquals(SeatReservationEvidence.Found(active), prove(active, old, expectedId = "new"))
    }

    @Test fun onlyExactCurrentIdentityCanConfirm() {
        assertEquals(SeatReservationEvidence.Found(active), prove(active, active))
        val unknown = listOf(active.copy(date = null), active.copy(startMinute = 990),
            active.copy(roomId = null), active.copy(endMinute = 1230), active.copy(seat = null),
            active.copy(status = null), active.copy(status = 99), active.copy(reserveId = null))
        for (row in unknown) assertEquals(SeatReservationEvidence.Unknown, prove(row), row.toString())
        assertEquals(SeatReservationEvidence.Unknown, prove(active, expectedId = "another"))
        assertEquals(SeatReservationEvidence.Unknown, prove(active, active.copy(reserveId = "another")))
        assertEquals(SeatReservationEvidence.Unknown, prove(active, active.copy(status = SeatReservationRecord.STATUS_CANCELLED)))
        assertEquals(SeatReservationEvidence.Unknown, prove(active, active.copy(date = day.minusDays(1))))
        assertEquals(SeatReservationEvidence.Unknown, prove(old.copy(reserveId = null), active))
    }

    @Test fun onlyCompleteAndDisjointEvidenceProvesAbsence() {
        assertEquals(SeatReservationEvidence.Absent, prove())
        assertEquals(SeatReservationEvidence.Absent, prove(active.copy(endMinute = 960, startMinute = 840)))
        assertEquals(SeatReservationEvidence.Absent, prove(active.copy(roomId = segment.room.id + 1)))
        assertEquals(SeatReservationEvidence.Unknown, prove(active.copy(roomId = segment.room.id + 1), expectedId = "new"))
        assertEquals(SeatReservationEvidence.Unknown,
            SeatReservationsResult.Success(day, listOf(active), completePage = false).evidenceFor(day, segment))
        assertEquals(SeatReservationEvidence.Unknown,
            SeatReservationsResult.Success(day.plusDays(1), emptyList()).evidenceFor(day, segment))
    }
}
