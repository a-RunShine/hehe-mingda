package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.*
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class SeatBookingReceiptTest {
    private val now = LocalDateTime.of(2027, 1, 7, 9, 0)
    private val date = now.toLocalDate()
    private val room = SeatRooms.NAN_GUAN_2F_B
    private fun plan(vararg states: SegmentStatus, seat: String = "007"): DayPlan {
        val segments = states.mapIndexed { i, state ->
            ReservationSegment(date, room, seat, 600 + 60 * i, 660 + 60 * i,
                status = state, reserveId = if (state == SegmentStatus.RESERVED) "fixture-$i" else null,
                failureReason = if (state == SegmentStatus.FAILED) "学校拒绝该时段" else null)
        }
        return DayPlan(date, room, seat, StudyPeriod(600, 600 + 60 * states.size), segments, emptyList())
    }
    private fun ledger(plan: DayPlan, entries: List<SeatAttendanceRecord> = emptyList(),
                       status: SeatLedgerRunStatus? = SeatLedgerRunStatus.SUCCESS) =
        SeatTodayResult.Present(SeatLedgerRecord(plan.date, plan.room, plan.seat, plan.studyPeriod,
            plan.segments, plan.uncovered, status = status, completed = true, updatedAt = now,
            attendance = entries))
    private fun immediate(plan: DayPlan, ledger: SeatTodayResult? = null) =
        bookingReceipt(plan, BookingRunOutcome.Planned(date, plan), ledger, now = now)!!

    @Test fun loadingNeverDisplaysPreviousReservationOrCheckIn() {
        val receipt = bookingReceipt(plan(SegmentStatus.PLANNED), ledger = ledger(plan(SegmentStatus.RESERVED, seat = "099")),
            submitting = true, now = now)!!
        assertEquals(ReceiptKind.SUBMITTING, receipt.kind)
        assertEquals("007", receipt.seatLabel)
        assertTrue(receipt.blocksResubmit)
        assertTrue(receipt.attendanceRows.isEmpty())
    }
    @Test fun confirmationIsEvidencePerSegmentNotTheLedgerTitle() {
        val plan = plan(SegmentStatus.RESERVED_UNVERIFIED)
        val receipt = bookingReceipt(ledger = ledger(plan), now = now)!!
        assertEquals(ReceiptKind.UNVERIFIED, receipt.kind)
        assertEquals("待核验", receipt.slots.single().label)
        assertTrue(receipt.blocksResubmit)
        assertTrue(receipt.attendanceRows.isEmpty())
    }
    @Test fun confirmedPartialAndUnknownRemainSeparatelyVisibleWithoutDuplicateFailedSlots() {
        val mixed = plan(SegmentStatus.RESERVED, SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.FAILED)
        val combined = mixed.copy(uncovered = listOf(UncoveredInterval(720, 780, UncoveredReason.BOOKING_FAILED)))
        val receipt = immediate(combined)
        assertEquals(ReceiptKind.PARTIAL, receipt.kind)
        assertEquals(listOf("已确认", "待核验", "失败"), receipt.slots.map { it.label })
        assertEquals("学校拒绝该时段", receipt.slots.last().detail)
        assertTrue(receipt.blocksResubmit)
    }
    @Test fun schoolConfirmedOneSegmentIsNotFullCoverageWhenAnotherIntervalIsUncovered() {
        val p = plan(SegmentStatus.RESERVED)
        val partial = immediate(p.copy(uncovered = listOf(UncoveredInterval(660, 720, UncoveredReason.BOOKING_FAILED))))
        assertEquals(ReceiptKind.PARTIAL, partial.kind)
        assertEquals("未覆盖", partial.slots.last().label)
    }
    @Test fun endpointFailureCanNeverBorrowEarlierSuccess() {
        val chosen = plan(SegmentStatus.PLANNED)
        val previous = ledger(plan(SegmentStatus.RESERVED))
        val receipt = bookingReceipt(chosen, BookingRunOutcome.NeedsHuman("请前往学校页面确认"), previous, now = now)!!
        assertEquals(ReceiptKind.NEEDS_HUMAN, receipt.kind)
        assertTrue(receipt.blocksResubmit)
        assertTrue(receipt.slots.none { it.label == "已确认" })
    }
    @Test fun missingAndCorruptLedgersAreNotReservations() {
        assertNull(bookingReceipt(ledger = SeatTodayResult.Missing, now = now))
        val bad = bookingReceipt(ledger = SeatTodayResult.Corrupt("缺少字段"), now = now)!!
        assertEquals(ReceiptKind.UNREADABLE, bad.kind)
        assertTrue(bad.blocksResubmit)
    }
    @Test fun reopenedLedgerShowsOriginalRoomPaddedSeatAndActualConfirmedTimes() {
        val receipt = bookingReceipt(ledger = ledger(plan(SegmentStatus.RESERVED)), now = now)!!
        assertEquals(ReceiptKind.CONFIRMED, receipt.kind)
        assertEquals(room.name, receipt.roomLabel)
        assertEquals("007", receipt.seatLabel)
        assertEquals("10:00–11:00", receipt.slots.single().range)
        assertTrue(receipt.attendanceRows.none { it.title == "已签到" })
    }
    @Test fun matchesAttendanceOnlyForThisBookingAndRefreshesWindowsFromClock() {
        val p = plan(SegmentStatus.RESERVED)
        val stored = ledger(p)
        val early = bookingReceipt(ledger = stored, now = now)!!
        val open = bookingReceipt(ledger = stored, now = now.withHour(10))!!
        assertNotEquals(early.attendanceRows.single().title, open.attendanceRows.single().title)
        assertTrue(early.attendanceRows.single().detail.contains("本机签到参考：09:40–10:20"))
        val checked = SeatAttendanceRecord(date, p.seat, 600, 660, checkInStatus = CheckInStatus.CHECKED_IN)
        val confirmed = bookingReceipt(ledger = ledger(p, listOf(checked)), now = now)!!
        assertEquals("已签到", confirmed.attendanceRows.single().title)
        val stray = ledger(plan(SegmentStatus.RESERVED, seat = "099"), listOf(checked.copy(seat = "099")))
        assertFalse(immediate(p, stray).attendanceRows.any { it.title == "已签到" })
    }
    @Test fun rejectedAndWaitingAreNotInterchangeable() {
        assertFalse(immediate(plan(SegmentStatus.FAILED)).blocksResubmit)
        assertTrue(immediate(plan(SegmentStatus.SUBMITTING)).blocksResubmit)
        assertTrue(bookingReceipt(plan(SegmentStatus.PLANNED), BookingRunOutcome.AlreadyRunning, now = now)!!.blocksResubmit)
    }
}
