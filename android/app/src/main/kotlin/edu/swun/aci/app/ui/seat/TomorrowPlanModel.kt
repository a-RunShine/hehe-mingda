package edu.swun.aci.app.ui.seat

import edu.swun.aci.app.seat.SeatAlarmPlanner
import edu.swun.aci.seat.AreaDayAvailability
import edu.swun.aci.seat.SeatAreas
import edu.swun.aci.seat.SeatReservationQueryOutcome
import edu.swun.aci.seat.SeatRules
import edu.swun.aci.seat.SeatSessionState
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class NextSeatPlan(val target: LocalDate, val studyDay: String, val runDay: String) {
    companion object {
        private val dayFormat = DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE)
        fun at(now: LocalDateTime): NextSeatPlan {
            val today = now.toLocalDate()
            // A newly configured alarm cannot run retroactively at the already-reached 18:00 instant.
            val next = SeatAlarmPlanner.nextOpenAt(now).toLocalDate()
            val target = SeatRules.bookingDateForOpening(next)
            val relative = if (target == today.plusDays(1)) "明天" else "后天"
            return NextSeatPlan(target, "$relative · ${target.format(dayFormat)}", if (next == today) "今天" else "明天")
        }
    }
}

internal enum class PlanGate { WAIT, ADD_SEATS, CONNECT, RECHECK, READY }

internal fun planGate(loaded: Boolean, size: Int, session: SeatSessionState?) = when {
    !loaded -> PlanGate.WAIT
    size == 0 -> PlanGate.ADD_SEATS
    session == null -> PlanGate.WAIT
    session == SeatSessionState.CHECK_FAILED -> PlanGate.RECHECK
    session != SeatSessionState.CONNECTED -> PlanGate.CONNECT
    else -> PlanGate.READY
}

/** The prominent button can only set up or read a plan. Starting the daily alarm is a separate, confirmed intent. */
internal enum class PlanNextAction(val label: String, val actionable: Boolean = true) {
    PICK_SEAT("去地图选座"), CONNECT("连接校园账号"), RECHECK("重新检查登录"),
    READ_PREVIEW("预览可用时段"), REFRESH_PREVIEW("重新预览"), LOADING_PREVIEW("查询中…", false)
}

internal fun PlanGate.nextAction(querying: Boolean, hasPreview: Boolean): PlanNextAction? = when (this) {
    PlanGate.ADD_SEATS -> PlanNextAction.PICK_SEAT
    PlanGate.CONNECT -> PlanNextAction.CONNECT
    PlanGate.RECHECK -> PlanNextAction.RECHECK
    PlanGate.READY -> when {
        querying -> PlanNextAction.LOADING_PREVIEW
        hasPreview -> PlanNextAction.REFRESH_PREVIEW
        else -> PlanNextAction.READ_PREVIEW
    }
    PlanGate.WAIT -> null
}

internal enum class PlanTone { NORMAL, CAUTION, PROBLEM }
internal data class PlanReadout(val title: String, val detail: String, val rows: List<String>, val tone: PlanTone)

internal fun previewReadout(result: SeatReservationQueryOutcome, target: LocalDate): PlanReadout? {
    fun unknownRows(unknown: List<AreaDayAvailability.Unknown>) = unknown.map {
        "${SeatAreas.byIdOrNull(it.areaId)?.shortName ?: it.areaId}未核验：${it.reason.label}"
    }
    return when (result) {
        is SeatReservationQueryOutcome.Planned -> {
            val plan = result.plan
            if (plan.date != target) return null
            val full = result.fullCover && plan.uncovered.isEmpty() && plan.segments.isNotEmpty()
            val rows = plan.segments.mapIndexed { i, seg -> "第${i + 1}段　${seg.timeRangeText}" } +
                plan.uncovered.map { "未覆盖 ${it.timeRangeText}：${it.reason.label}" } + unknownRows(result.unknownAreas)
            val span = plan.segments.takeIf { it.isNotEmpty() }?.let { "${it.first().startText}–${it.last().endText} · ${it.size} 段" }
            PlanReadout(when {
                plan.segments.isEmpty() -> "没有可提交的时段"
                full -> "同座可覆盖全程"
                else -> "只能覆盖部分时段"
            }, listOfNotNull(result.chosen.display, span).joinToString(" · "), rows,
                if (full && result.unknownAreas.isEmpty()) PlanTone.NORMAL else PlanTone.CAUTION)
        }
        is SeatReservationQueryOutcome.NoUsableSeat -> if (result.date != target) null else
            if (result.unknownAreas.isEmpty()) PlanReadout("候选座位没有可用时段", "试试换时段或加一个备用座。", emptyList(), PlanTone.NORMAL)
            else PlanReadout("未找到可确认的空座", "有区域未核验，不能判定候选座位已满。", unknownRows(result.unknownAreas), PlanTone.CAUTION)
        is SeatReservationQueryOutcome.SessionRequired -> PlanReadout(
            if (result.state == SeatSessionState.CHECK_FAILED) "未能核验登录状态" else "需要连接图书馆",
            result.detail ?: "本次未取得座位状态。", emptyList(), PlanTone.CAUTION)
        is SeatReservationQueryOutcome.QueryFailed -> PlanReadout("暂未查到座位状态", result.message, emptyList(), PlanTone.PROBLEM)
        is SeatReservationQueryOutcome.Invalid -> PlanReadout("请调整计划", result.errors.joinToString("；") { it.message }, emptyList(), PlanTone.CAUTION)
    }
}
