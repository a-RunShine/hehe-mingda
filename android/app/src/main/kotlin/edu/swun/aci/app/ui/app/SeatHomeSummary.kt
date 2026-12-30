package edu.swun.aci.app.ui.app

import edu.swun.aci.app.ui.seat.ReceiptTone
import edu.swun.aci.app.ui.seat.attendanceReceiptRow
import edu.swun.aci.seat.SeatAttendancePlanner
import edu.swun.aci.seat.SeatLedgerLoad
import edu.swun.aci.seat.SeatLedgerRunStatus
import edu.swun.aci.seat.SegmentStatus
import java.time.LocalDate
import java.time.LocalDateTime

enum class SeatHomeTone { NEUTRAL, LIVE, DONE, ATTENTION }

/** Only confirmed reservation groups appear as tickets. Other results stay separate. */
data class SeatHomeItem(
    val areaName: String,
    val seat: String,
    val timeRange: String,
    val attendance: String = "签到状态待确认",
    val instruction: String = "到馆后请在超星核对。",
    val tone: SeatHomeTone = SeatHomeTone.NEUTRAL,
)

data class SeatHomeSummary(
    val dateText: String,
    val items: List<SeatHomeItem>,
    val issue: String? = null,
)

/** Read-only: no login, network, scheduling or attendance action on return to Home. */
internal fun projectSeatHomeSummary(
    date: LocalDate,
    load: SeatLedgerLoad,
    now: LocalDateTime,
): SeatHomeSummary? {
    val relative = when (date) {
        now.toLocalDate() -> "今天 · "
        now.toLocalDate().plusDays(1) -> "明天 · "
        else -> ""
    }
    val day = "${relative}${date.monthValue}月${date.dayOfMonth}日"
    val record = when (load) {
        SeatLedgerLoad.Missing -> return null
        is SeatLedgerLoad.Corrupt -> return SeatHomeSummary(day, emptyList(), "无法读取预约结果，请先到超星核对")
        is SeatLedgerLoad.Loaded -> load.record
    }
    val names = record.segments.associate { it.room.id to it.room.name }
    val views = SeatAttendancePlanner.project(record.segments, record.attendance, now)
    val tickets = views.sortedBy { it.startMinute }.map { view ->
        val row = attendanceReceiptRow(view)
        val tone = when (row.tone) {
            ReceiptTone.LIVE -> SeatHomeTone.LIVE
            ReceiptTone.OK -> SeatHomeTone.DONE
            ReceiptTone.NOTICE, ReceiptTone.ERROR -> SeatHomeTone.ATTENTION
            ReceiptTone.NEUTRAL -> SeatHomeTone.NEUTRAL
        }
        SeatHomeItem(
            areaName = view.roomId?.let(names::get) ?: "图书馆",
            seat = view.seat,
            timeRange = view.timeRangeText,
            attendance = row.title,
            instruction = row.detail,
            tone = tone,
        )
    }
    val unknown = record.segments.filter { it.status in setOf(SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.SUBMITTING) }
        .map { it.timeRangeText }.distinct()
    val cancelled = record.segments.filter { it.status == SegmentStatus.CANCELLED }.map { it.timeRangeText }.distinct()
    val notBooked = (record.uncovered.map { it.timeRangeText } + record.segments
        .filter { it.status in setOf(SegmentStatus.FAILED, SegmentStatus.UNCOVERED) }.map { it.timeRangeText }).distinct().filterNot { it in cancelled || it in unknown }
    val issue = buildList {
        if (cancelled.isNotEmpty()) add("${cancelled.joinToString("、")} 校方已取消")
        if (unknown.isNotEmpty()) add("${unknown.joinToString("、")} 预约结果待核对，请先别重复提交")
        if (notBooked.isNotEmpty()) add("${notBooked.joinToString("、")} 未订到")
        if (isEmpty()) when (record.status) {
            SeatLedgerRunStatus.PARTIAL -> add("只订到部分时段")
            SeatLedgerRunStatus.NEEDS_HUMAN -> add("有预约需要人工处理，请到超星核对")
            SeatLedgerRunStatus.NO_SEAT, SeatLedgerRunStatus.FAILED -> add("本次预约未成功")
            else -> Unit
        }
    }.joinToString("；").ifEmpty { null }
    return if (tickets.isEmpty() && issue == null) null else SeatHomeSummary(day, tickets, issue)
}
