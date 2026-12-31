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

    @Test fun interruptedSubmitShowsOnlyFreshAndMatchingPartialEvidence() {
        val chosen = plan(SegmentStatus.PLANNED, SegmentStatus.PLANNED)
        val p = plan(SegmentStatus.RESERVED, SegmentStatus.PLANNED)
        val returned = BookingRunOutcome.NeedsHuman("需要前往学校核对")
        val saved = ledger(p, status = SeatLedgerRunStatus.NEEDS_HUMAN)
        fun run(result: SeatTodayResult, start: LocalDateTime) =
            bookingReceipt(chosen, returned, result, now = now, attemptStartedAt = start)!!
        val fresh = run(saved, now.minusSeconds(1))
        assertEquals(ReceiptKind.PARTIAL, fresh.kind)
        assertEquals(listOf("已确认", "未确认"), fresh.slots.map { it.label })
        assertTrue(fresh.blocksResubmit)
        assertEquals(ReceiptKind.NEEDS_HUMAN, run(saved, now.plusSeconds(1)).kind)
        assertEquals(ReceiptKind.NEEDS_HUMAN, run(ledger(p.copy(seat = "099"),
            status = SeatLedgerRunStatus.NEEDS_HUMAN), now.minusSeconds(1)).kind)
    }

    @Test fun interruptedSecondBookingDoesNotBorrowMorningSuccess() {
        val chosen = plan(SegmentStatus.PLANNED, SegmentStatus.PLANNED)
        val savedToday = plan(SegmentStatus.RESERVED, SegmentStatus.RESERVED_UNVERIFIED)
        val morning = savedToday.segments.first().copy(startMinute = 420, endMinute = 480, seat = "091", reserveId = "older")
        val fullLedger = ledger(savedToday.copy(segments = listOf(morning) + savedToday.segments),
            status = SeatLedgerRunStatus.NEEDS_HUMAN)
        val receipt = bookingReceipt(chosen, BookingRunOutcome.NeedsHuman("需核对"),
            fullLedger, now = now, attemptStartedAt = now.minusSeconds(1))!!
        assertEquals(ReceiptKind.PARTIAL, receipt.kind)
        assertEquals(listOf("10:00–11:00", "11:00–12:00"), receipt.slots.map { it.range })
        val onlyMorning = ledger(savedToday.copy(segments = listOf(morning)), status = SeatLedgerRunStatus.NEEDS_HUMAN)
        assertEquals(ReceiptKind.NEEDS_HUMAN, bookingReceipt(chosen, BookingRunOutcome.NeedsHuman("需核对"),
            onlyMorning, now = now, attemptStartedAt = now.minusSeconds(1))!!.kind)
    }

    @Test fun officialPendingAndUnknownAreNotTimerBasedCompletions() {
        fun row(i: CheckInStatus, o: CheckOutStatus = CheckOutStatus.NOT_DUE): ReceiptAttendanceRow {
            val p = plan(SegmentStatus.RESERVED)
            val log = SeatAttendanceRecord(date, p.seat, 600, 660, checkInStatus = i, checkOutStatus = o, roomId = room.id)
            return bookingReceipt(ledger = ledger(p, listOf(log)), now = now)!!.attendanceRows.single()
        }
        assertEquals("签到状态待核对", row(CheckInStatus.STATUS_UNKNOWN).title)
        assertTrue(row(CheckInStatus.OFFICIAL_ACTION_REQUIRED).detail.contains("校方记录仍待履约"))
        assertEquals("签到待核验", row(CheckInStatus.CHECKED_IN_UNVERIFIED).title)
        assertEquals("已签到 · 待签退", row(CheckInStatus.CHECKED_IN, CheckOutStatus.OFFICIAL_ACTION_REQUIRED).title)
        assertEquals("预约已结束", row(CheckInStatus.STATUS_UNKNOWN, CheckOutStatus.CHECKED_OUT).title)
    }

    @Test fun confirmedSchoolCancellationReplacesOldSuccessAndDoesNotPromptCheckIn() {
        val p = plan(SegmentStatus.RESERVED)
        val later = p.copy(segments = p.segments.map { it.copy(status = SegmentStatus.CANCELLED) })
        val refreshed = immediate(p, ledger(later))
        assertEquals(ReceiptKind.CANCELLED, refreshed.kind)
        assertEquals("已取消", refreshed.slots.single().label)
        assertFalse(refreshed.blocksResubmit)
        assertTrue(refreshed.attendanceRows.isEmpty())
        assertEquals(refreshed.kind, bookingReceipt(ledger = ledger(later), now = now)?.kind)
        val unrelated = later.copy(segments = later.segments.map { it.copy(reserveId = "other-confirmation") })
        assertEquals(ReceiptKind.CONFIRMED, immediate(p, ledger(unrelated)).kind)
    }

    @Test fun cancelledMorningIsHistoryButNewRequestStillOwnsItsReceipt() {
        val morning = plan(SegmentStatus.CANCELLED, seat = "080")
        val history = bookingReceipt(ledger = ledger(morning), now = now)!!
        assertTrue(history.isInactiveHistory(hasCurrentAttempt = false))
        val evening = plan(SegmentStatus.PLANNED, seat = "077").copy(
            studyPeriod = StudyPeriod(1020, 1260), segments = listOf(
                ReservationSegment(date, room, "077", 1020, 1260, status = SegmentStatus.PLANNED)))
        fun newer(outcome: BookingRunOutcome): SeatBookingReceiptUi = bookingReceipt(evening, outcome,
            ledger = ledger(morning), now = now, attemptStartedAt = now.minusSeconds(1))!!
        val failed = newer(BookingRunOutcome.Planned(date, evening.copy(segments = evening.segments.map {
            it.copy(status = SegmentStatus.FAILED, failureReason = "test refusal") })))
        assertFalse(failed.isInactiveHistory(hasCurrentAttempt = true))
        assertEquals(ReceiptKind.FAILED, failed.kind)
        assertEquals("077", failed.seatLabel)
        assertEquals("17:00–21:00", failed.slots.single().range)
        val unknown = newer(BookingRunOutcome.NeedsHuman("test unknown"))
        assertFalse(unknown.isInactiveHistory(hasCurrentAttempt = true))
        assertTrue(unknown.blocksResubmit)
        assertEquals("077", unknown.seatLabel)
        val confirmed = newer(BookingRunOutcome.Planned(date, evening.copy(segments = evening.segments.map {
            it.copy(status = SegmentStatus.RESERVED, reserveId = "new") })))
        assertEquals(ReceiptKind.CONFIRMED, confirmed.kind)
        assertEquals("077", confirmed.seatLabel)
        assertEquals("17:00–21:00", confirmed.slots.single().range)
        val mixed = bookingReceipt(ledger = ledger(plan(SegmentStatus.CANCELLED, SegmentStatus.FAILED)), now = now)!!
        assertEquals(ReceiptKind.NO_ACTIVE, mixed.kind)
        assertTrue(mixed.isInactiveHistory(hasCurrentAttempt = false))
        assertFalse(mixed.isInactiveHistory(hasCurrentAttempt = true))
    }

    @Test fun cancelledSegmentCannotEndOrRequestCheckInForTheOtherSegment() {
        val p = plan(SegmentStatus.CANCELLED, SegmentStatus.RESERVED)
        val receipt = bookingReceipt(ledger = ledger(p), now = now)!!
        assertEquals(ReceiptKind.PARTIAL, receipt.kind)
        assertEquals(listOf("已取消", "已确认"), receipt.slots.map { it.label })
        assertEquals("11:00–12:00", receipt.attendanceRows.single().range)
        assertTrue(receipt.summary.contains("1 段已取消"))
    }

    @Test fun withoutMatchingIdOrFreshTimestampDoNotAttachHistoricalCheckInToNewRequest() {
        val original = plan(SegmentStatus.RESERVED)
        val p = original.copy(segments = original.segments.map { it.copy(reserveId = null) })
        val checked = SeatAttendanceRecord(date, p.seat, 600, 660, checkInStatus = CheckInStatus.CHECKED_IN)
        val row = immediate(p, ledger(p, listOf(checked))).attendanceRows.single()
        assertEquals("签到状态待核对", row.title)
        assertTrue(row.detail.contains("09:40–10:20"))
    }
    @Test fun elapsedConfirmedReceiptIsHistoryNotAnActiveReservation() {
        val p = plan(SegmentStatus.RESERVED).copy(seat = "072", segments = listOf(
            ReservationSegment(date, room, "072", 840, 1080, status = SegmentStatus.RESERVED, reserveId = "fixture-072")))
            .copy(studyPeriod = StudyPeriod(840, 1080))
        val at = date.atTime(18, 56)
        val history = bookingReceipt(ledger = ledger(p), now = at)!!
        assertEquals("预约时段已结束", history.title)
        assertFalse(history.blocksResubmit)
        assertFalse(history.showOnFinder)
        assertTrue(history.attendanceRows.isEmpty())
        assertNotEquals("已确认", history.slots.single().label)
        val current = bookingReceipt(p, BookingRunOutcome.Planned(date, p), ledger(p), now = at)!!
        assertEquals(history.kind, current.kind)
        assertEquals(ReceiptKind.CONFIRMED, bookingReceipt(ledger = ledger(p), now = date.atTime(17, 59))!!.kind)
        assertTrue(bookingReceipt(ledger = ledger(p), now = date.atTime(17, 59))!!.showOnFinder)
        assertFalse(bookingReceipt(ledger = ledger(p), now = date.atTime(18, 0))!!.showOnFinder)
    }

    @Test fun earlierSegmentDoesNotHideLaterStillValidBooking() {
        val p = plan(SegmentStatus.RESERVED, SegmentStatus.RESERVED)
        val ui = bookingReceipt(ledger = ledger(p), now = date.atTime(11, 15))!!
        assertTrue(ui.showOnFinder)
        assertEquals(listOf("时段已过", "已确认"), ui.slots.map { it.label })
        assertFalse(bookingReceipt(ledger = ledger(p), now = date.plusDays(1).atTime(9, 0))!!.showOnFinder)
    }

}
