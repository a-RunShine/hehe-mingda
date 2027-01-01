package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SeatPlanPreviewTest {
    private val date = LocalDate.of(2027, 1, 2)
    private val area = SeatAreas.ALL.first()
    private val key = SeatKey(area.roomId, "001")
    private val scope = PlanPreviewScope(date, SeatMode.TOMORROW, 1, 1, StudyPeriod(600, 720), listOf(key))
    private val expired = SeatReservationQueryOutcome.SessionRequired(SeatSessionState.EXPIRED, "synthetic")
    private val noSeat = SeatReservationQueryOutcome.NoUsableSeat(date, scope.period, NoSeatReason.NO_AVAILABILITY)

    @Test fun staleSessionResultMustNotBeDeliveredToGlobalLoginObserver() {
        val old = SeatPlanPreview(scope)
        val oldTicket = requireNotNull(old.begin())
        val afterLogin = scope.copy(session = 2)
        val new = SeatPlanPreview(afterLogin)
        val newTicket = requireNotNull(new.begin())
        val published = mutableListOf<SeatSessionState>()
        (old.finish(oldTicket, new, afterLogin, expired) as? SeatReservationQueryOutcome.SessionRequired)?.let { published += it.state }
        assertEquals(emptyList<SeatSessionState>(), published)
        assertNull(new.outcome)
        assertTrue(new.busy)
        assertEquals(noSeat, new.finish(newTicket, new, afterLogin, noSeat))
    }

    @Test fun sameValuesAfterLeavingAndReturningStillBelongToDifferentOwners() {
        val first = SeatPlanPreview(scope)
        val ticket = requireNotNull(first.begin())
        val replacement = SeatPlanPreview(scope.copy())
        assertNull(first.finish(ticket, replacement, scope, expired))
        assertNull(first.outcome)
    }

    @Test fun editsBeforeRecompositionCannotDeliverAnOldResponse() {
        val changes = listOf(scope.copy(mode = SeatMode.TODAY), scope.copy(session = 2),
            scope.copy(agendaRevision = 2), scope.copy(period = StudyPeriod(660,780)),
            scope.copy(candidates = emptyList()), scope.copy(date = date.plusDays(1)))
        for (changed in changes) {
            val old = SeatPlanPreview(scope)
            val oldTicket = requireNotNull(old.begin())
            assertNull(old.finish(oldTicket, old, changed, expired))
        }
    }

    @Test fun noDoubleStartOrDoubleDelivery() {
        val p = SeatPlanPreview(scope)
        val ticket = requireNotNull(p.begin()); assertNull(p.begin())
        assertSame(noSeat, p.finish(ticket, p, scope, noSeat))
        assertNull(p.finish(ticket, p, scope, expired))
        assertSame(noSeat, p.outcome)
        val newest = requireNotNull(p.begin())
        assertNull(p.finish(ticket, p, scope, expired))
        assertTrue(p.busy)
        assertSame(noSeat, p.finish(newest, p, scope, noSeat))
    }

    @Test fun foreignEmptyResultCannotPretendThisPlanHasNoSeats() {
        for (bad in listOf(noSeat.copy(date = date.plusDays(1)), noSeat.copy(studyPeriod = StudyPeriod(660,780)))) {
            val p = SeatPlanPreview(scope)
            assertTrue(p.finish(requireNotNull(p.begin()), p, scope, bad) is SeatReservationQueryOutcome.QueryFailed)
        }
    }

    @Test fun aPlanForAnotherCandidateCannotBeShownAsMyPreview() {
        val wrong = key.copy(seatNum = "002")
        val plan = DayPlan(date, area.room, wrong.seatNum, scope.period,
            listOf(ReservationSegment(date, area.room, wrong.seatNum, 600, 720)), emptyList())
        val payload = SeatReservationQueryOutcome.Planned(plan, wrong, true,600,720,emptyList(),0,4)
        val p = SeatPlanPreview(scope)
        assertTrue(p.finish(requireNotNull(p.begin()), p, scope, payload) is SeatReservationQueryOutcome.QueryFailed)
    }
}
