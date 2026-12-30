package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.*
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class TomorrowPlanModelTest {
    private val date = LocalDate.of(2027, 1, 8)
    private val key = SeatKey(SeatAreas.ALL.last().roomId, "399")
    private val period = StudyPeriod(480, 960)
    private fun segment(start: Int, end: Int) = ReservationSegment(date, key.area.room, key.seatNum, start, end)
    private fun planned(segments: List<ReservationSegment>, gaps: List<UncoveredInterval> = emptyList(), full: Boolean = true) =
        SeatReservationQueryOutcome.Planned(DayPlan(date, key.area.room, key.seatNum, period, segments, gaps),
            key, full, 480, 960, emptyList(), 0, 4)

    @Test fun nextRunNeverCallsTheDayAfterTomorrowTomorrow() {
        val before = LocalDateTime.of(2026,12,31,17,59)
        val first = NextSeatPlan.at(before)
        val second = NextSeatPlan.at(before.plusMinutes(2))
        assertEquals("今天", first.runDay)
        assertEquals(LocalDate.of(2027,1,1),first.target)
        assertEquals("明天 · 1月1日 周五",first.studyDay)
        assertEquals("明天",second.runDay)
        assertEquals("后天 · 1月2日 周六",second.studyDay)
    }

    @Test fun exactOpeningInstantShowsTheNextSchedulableAlarmNotTheOneAlreadyDue() {
        val at = LocalDateTime.of(2027, 1, 7, 18, 0)
        val justBefore = NextSeatPlan.at(at.minusNanos(1))
        val exact = NextSeatPlan.at(at)
        assertEquals(date, justBefore.target)
        assertEquals("今天", justBefore.runDay)
        assertEquals(date.plusDays(1), exact.target)
        assertEquals("明天", exact.runDay)
        assertEquals(exact, NextSeatPlan.at(at.plusNanos(1)))
    }

    @Test fun aSeatAndVerifiedSessionAreRequiredToArm() {
        assertEquals(PlanGate.WAIT, planGate(false, 1, SeatSessionState.CONNECTED))
        assertEquals(PlanGate.WAIT, planGate(true, 1, null))
        assertEquals(PlanGate.ADD_SEATS, planGate(true, 0, SeatSessionState.CONNECTED))
        assertEquals(PlanGate.CONNECT, planGate(true, 2, SeatSessionState.EXPIRED))
        assertEquals(PlanGate.CONNECT, planGate(true, 2, SeatSessionState.NOT_LOGGED_IN))
        assertEquals(PlanGate.RECHECK, planGate(true, 2, SeatSessionState.CHECK_FAILED))
        assertEquals(PlanGate.READY, planGate(true, 2, SeatSessionState.CONNECTED))
    }

    @Test fun planHasOnlyOneNextActionAndItNeverEnablesBooking() {
        assertEquals(PlanNextAction.PICK_SEAT, PlanGate.ADD_SEATS.nextAction(false, false))
        assertEquals(PlanNextAction.CONNECT, PlanGate.CONNECT.nextAction(false, false))
        assertEquals(PlanNextAction.RECHECK, PlanGate.RECHECK.nextAction(false, false))
        assertEquals(PlanNextAction.READ_PREVIEW, PlanGate.READY.nextAction(false, false))
        assertNull(PlanGate.WAIT.nextAction(false, false))
        assertEquals(PlanNextAction.REFRESH_PREVIEW, PlanGate.READY.nextAction(false, true))
        assertEquals(PlanNextAction.LOADING_PREVIEW, PlanGate.READY.nextAction(true, true))
        assertFalse(PlanNextAction.LOADING_PREVIEW.actionable)
        assertEquals(PlanNextAction.CONNECT, PlanGate.CONNECT.nextAction(true, true))
    }

    @Test fun fullIsAPreviewNotAReceiptAndDistinguishesSegments() {
        val outcome = planned(listOf(segment(480,840),segment(840,960)))
        val view = previewReadout(outcome,date)!!
        assertEquals("同座可覆盖全程",view.title)
        assertTrue(view.detail.contains("08:00–16:00 · 2 段"))
        assertTrue(view.rows[0].contains("08:00–14:00"))
        assertTrue(view.rows[1].contains("14:00–16:00"))
        assertNull(previewReadout(outcome,date.plusDays(1)))
    }

    @Test fun quotaGapIsNotDisplayedAsBookableEvenWhenAvailabilityIsLonger() {
        val outcome = planned(listOf(segment(480,840)),listOf(UncoveredInterval(840,960,UncoveredReason.OVER_SEGMENT_LIMIT)),false)
        val view = previewReadout(outcome,date)!!
        assertEquals("只能覆盖部分时段",view.title)
        assertTrue(view.detail.contains("08:00–14:00"))
        assertTrue(view.rows.any { it.contains("未覆盖 14:00–16:00") })
        assertEquals("没有可提交的时段", previewReadout(planned(emptyList(), full = false),date)!!.title)
    }

    @Test fun unknownAreasAreNotOccupiedOrSuccessful() {
        val unknown = AreaDayAvailability.Unknown(key.area.id,date,AreaUnknownReason.TRANSPORT_FAILED)
        val outcome = SeatReservationQueryOutcome.NoUsableSeat(date,period,NoSeatReason.NO_AVAILABILITY,listOf(unknown))
        val view = previewReadout(outcome,date)!!
        assertEquals("未找到可确认的空座",view.title)
        assertTrue(view.rows.single().contains("网络查询失败"))
        assertNull(previewReadout(outcome,date.plusDays(1)))
        assertNotEquals(view.title,previewReadout(outcome.copy(unknownAreas=emptyList()),date)!!.title)
    }
}
