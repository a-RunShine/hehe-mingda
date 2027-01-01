package edu.swun.aci.app.ui.seat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import edu.swun.aci.seat.SeatKey
import edu.swun.aci.seat.SeatReservationQueryOutcome
import edu.swun.aci.seat.StudyPeriod
import java.time.LocalDate

internal data class PlanPreviewScope(
    val date: LocalDate, val mode: SeatMode, val session: Int, val agendaRevision: Int,
    val period: StudyPeriod, val candidates: List<SeatKey>,
)

/** One visible read-only preview. No scheduling or booking command is available here. */
internal class SeatPlanPreview(val scope: PlanPreviewScope) {
    class Ticket internal constructor()
    private sealed interface State {
        data object Idle : State
        data class Reading(val ticket: Ticket) : State
        data class Finished(val result: SeatReservationQueryOutcome) : State
    }

    private var state: State by mutableStateOf(State.Idle)
    val busy: Boolean get() = state is State.Reading
    val outcome: SeatReservationQueryOutcome? get() = (state as? State.Finished)?.result

    fun begin(): Ticket? {
        if (busy || scope.mode != SeatMode.TOMORROW || scope.candidates.isEmpty()) return null
        return Ticket().also { state = State.Reading(it) }
    }

    fun finish(ticket: Ticket, visible: SeatPlanPreview, live: PlanPreviewScope, payload: SeatReservationQueryOutcome): SeatReservationQueryOutcome? {
        if ((state as? State.Reading)?.ticket !== ticket) return null
        if (visible !== this || scope != live) {
            state = State.Idle
            return null
        }
        val matches = when (payload) {
            is SeatReservationQueryOutcome.NoUsableSeat -> payload.date == scope.date && payload.studyPeriod == scope.period
            is SeatReservationQueryOutcome.Planned -> payload.plan.date == scope.date && payload.plan.studyPeriod == scope.period &&
                payload.chosen in scope.candidates && payload.plan.room.id == payload.chosen.roomId && payload.plan.seat == payload.chosen.seatNum
            else -> true
        }
        val accepted = if (matches) payload else SeatReservationQueryOutcome.QueryFailed("返回的预览与当前计划不符，请重新预览")
        state = State.Finished(accepted)
        return accepted
    }
}
