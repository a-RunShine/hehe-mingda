package edu.swun.aci.seat

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SeatLedgerAdmissionTest {
    @Test fun allLegacyGuardOutcomesRemainIdenticalAcrossMixedLedgerFacts() {
        val date = LocalDate.of(2027, 1, 1)
        val room = SeatRooms.NAN_GUAN_2F_B
        val time = date.atStartOfDay()
        val attendance = SeatAttendanceRecord(date, "013", 600, 660, roomId = room.id)
        val segment = ReservationSegment(date, room, "013", 600, 660)
        val segmentSets = listOf(emptyList<ReservationSegment>()) + SegmentStatus.entries.flatMap { status ->
            listOf(listOf(segment.copy(status = status)), listOf(segment.copy(status = status, reserveId = "fixture")))
        } + listOf(listOf(segment.copy(status = SegmentStatus.RESERVED),
            segment.copy(startMinute = 660, endMinute = 720, status = SegmentStatus.SUBMITTING)))
        val attempts = listOf(emptyList<SeatSubmitAttempt>()) + SeatAttemptOutcome.entries.map {
            listOf(SeatSubmitAttempt(time, "013", 600, 660, it))
        }
        for (segments in segmentSets) for (log in attempts) for (checked in listOf(false, true))
            for (completed in listOf(false, true)) for (status in listOf(null) + SeatLedgerRunStatus.entries) {
                val record = SeatLedgerRecord(date, room, "013", StudyPeriod(600, 720), segments, attempts = log,
                    completed = completed, status = status, updatedAt = time,
                    attendance = if (checked) listOf(attendance) else emptyList())
                // Independent spec: committed identities, staff challenges and indeterminate writes are not disposable.
                val freshPlanCanReplace = !checked && segments.none { it.reserveId != null || it.status == SegmentStatus.RESERVED } &&
                    log.none { it.outcome in setOf(SeatAttemptOutcome.SUBMITTED, SeatAttemptOutcome.TRANSPORT_FAILED,
                        SeatAttemptOutcome.VERIFIED_FOUND, SeatAttemptOutcome.VERIFY_FAILED) }
                val expected = when {
                    segments.any { it.status in setOf(SegmentStatus.SUBMITTING, SegmentStatus.RESERVED_UNVERIFIED) } ->
                        SeatLedgerAdmission.UNVERIFIED_WRITE
                    log.any { it.outcome == SeatAttemptOutcome.RISK_BLOCKED } -> SeatLedgerAdmission.SCHOOL_CHALLENGE
                    freshPlanCanReplace -> SeatLedgerAdmission.REPLACE_UNBOOKED
                    !completed || status == SeatLedgerRunStatus.NEEDS_HUMAN ||
                        segments.any { it.status == SegmentStatus.PLANNED } -> SeatLedgerAdmission.UNFINISHED_RUN
                    else -> SeatLedgerAdmission.APPEND
                }
                assertEquals(expected, record.manualBookingAdmission)
            }
    }
}
