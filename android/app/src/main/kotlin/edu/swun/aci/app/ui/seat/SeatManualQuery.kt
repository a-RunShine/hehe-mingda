package edu.swun.aci.app.ui.seat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import edu.swun.aci.seat.SeatKey
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SegmentStatus
import edu.swun.aci.seat.TodaySearchResult
import edu.swun.aci.seat.SeatTodayQueryOutcome
import edu.swun.aci.seat.TodaySeatCandidate
import java.time.LocalDate

/** All inputs that define ownership of a manual query result, not just the date. */
internal data class SeatQueryScope(
    val date: LocalDate,
    val mode: SeatMode,
    val session: Int,
    val agendaRevision: Int,
    val start: Int,
    val end: Int,
    val areas: Set<String>,
    val useNow: Boolean,
)

/** Identity, not value equality: A → B → A must not revive A's first request. */
internal class SeatQueryTicket internal constructor(val scope: SeatQueryScope)

internal sealed interface SeatManualQueryState {
    data object Idle : SeatManualQueryState
    data class Looking(val ticket: SeatQueryTicket) : SeatManualQueryState
    data class Result(val ticket: SeatQueryTicket, val outcome: SeatTodayQueryOutcome,
        val selected: TodaySeatCandidate?) : SeatManualQueryState
}

/** One scoped owner for request lifetime, outcome and selection. Consumers cannot write derived flags. */
internal class SeatManualQuery {
    private var state: SeatManualQueryState by mutableStateOf(SeatManualQueryState.Idle)

    fun current(scope: SeatQueryScope): SeatManualQueryState = when (val value = state) {
        SeatManualQueryState.Idle -> value
        is SeatManualQueryState.Looking -> value.takeIf { it.ticket.scope == scope } ?: SeatManualQueryState.Idle
        is SeatManualQueryState.Result -> value.takeIf { it.ticket.scope == scope } ?: SeatManualQueryState.Idle
    }

    fun begin(scope: SeatQueryScope): SeatQueryTicket? {
        if (current(scope) is SeatManualQueryState.Looking) return null
        return SeatQueryTicket(scope).also { state = SeatManualQueryState.Looking(it) }
    }

    fun complete(ticket: SeatQueryTicket, scope: SeatQueryScope, outcome: SeatTodayQueryOutcome,
        focused: SeatKey? = null): Boolean {
        val pending = state as? SeatManualQueryState.Looking ?: return false
        if (pending.ticket !== ticket || ticket.scope != scope) return false
        val checked = if (outcome is SeatTodayQueryOutcome.Evaluated && !outcome.result.belongsTo(scope))
            SeatTodayQueryOutcome.Failed("返回的日期、时段或区域与请求不符，请重新查座") else outcome
        val selected = (checked as? SeatTodayQueryOutcome.Evaluated)?.result?.all?.firstOrNull { it.key == focused }
        state = SeatManualQueryState.Result(ticket, checked, selected)
        return true
    }

    fun choose(scope: SeatQueryScope, candidate: TodaySeatCandidate?): Boolean {
        val result = current(scope) as? SeatManualQueryState.Result ?: return false
        if (candidate != null && (result.outcome as? SeatTodayQueryOutcome.Evaluated)?.result?.all?.contains(candidate) != true)
            return false
        state = result.copy(selected = candidate)
        return true
    }

    fun clear() { state = SeatManualQueryState.Idle }
}

private fun TodaySearchResult.belongsTo(scope: SeatQueryScope): Boolean {
    val known = knownAreas.toSet()
    val unknown = unknownAreas.map { it.areaId }.toSet()
    if (date != scope.date || known.intersect(unknown).isNotEmpty() ||
        known + unknown != scope.areas || unknownAreas.any { it.date != scope.date }) return false
    // The planner deliberately returns its current half-hour diagnostic window when
    // “now” cannot be booked. It is valid only as a non-bookable result with no choices.
    if (nowNotBookableReason != null) return scope.useNow && all.isEmpty()
    if (window.startMinute != scope.start || window.endMinute != scope.end ||
        effectiveStartMinute != scope.start) return false
    return all.all { candidate ->
        val area = SeatAreas.byRoomIdOrNull(candidate.key.roomId)
        area?.id in known && candidate.startMinute >= scope.start &&
            candidate.endMinute <= scope.end && candidate.startMinute < candidate.endMinute &&
            candidate.segments.all { segment ->
                segment.date == scope.date && segment.room.id == candidate.key.roomId &&
                    segment.seat == candidate.key.seatNum && segment.status == SegmentStatus.PLANNED &&
                    segment.startMinute >= candidate.startMinute && segment.endMinute <= candidate.endMinute
            }
    }
}
