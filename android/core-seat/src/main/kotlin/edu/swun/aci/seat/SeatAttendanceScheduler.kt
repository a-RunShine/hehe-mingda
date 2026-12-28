package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** 到点任务的种类：签到或签退。 */
enum class SeatAttendanceActionKind(val label: String) {
    CHECK_IN("签到"),
    CHECK_OUT("签退"),
}

/**
 * 某个连续坐在同一座位上的时间组（相邻同座已预约段合并后的结果）。
 *
 * 签到只在组首执行一次；签退只在组尾执行一次。状态来自账本里的
 * [SeatAttendanceRecord]；没有记录时视为未到窗口 / 未到时间。
 */
data class SeatAttendanceGroup(
    val date: LocalDate,
    val room: SeatRoom,
    val seat: String,
    val startMinute: Int,
    val endMinute: Int,
    val segments: List<ReservationSegment>,
    val checkInStatus: CheckInStatus = CheckInStatus.NOT_YET_WINDOW,
    val checkOutStatus: CheckOutStatus = CheckOutStatus.NOT_DUE,
)

/** 一次需要执行（或正在窗口内）的到点任务。 */
data class SeatAttendanceAction(
    val kind: SeatAttendanceActionKind,
    val group: SeatAttendanceGroup,
    /** 签到取组首段，签退取组尾段；直接作为阶段 3 的 `checkIn/checkOut(segment)` 入参。 */
    val anchorSegment: ReservationSegment,
    val windowStart: LocalDateTime,
    val windowEnd: LocalDateTime,
    /** 下一次应当被唤醒的时刻：窗口未开是窗口起点；窗口已开是当前时刻。 */
    val triggerAt: LocalDateTime,
    /** 传入的 now 是否已经落在弹性窗口内。 */
    val windowOpen: Boolean,
) {
    val date: LocalDate get() = group.date
    val room: SeatRoom get() = group.room
    val seat: String get() = group.seat
    val reserveId: String? get() = anchorSegment.reserveId
}

/** 账本里持久化的到点任务状态：按「日期 + 座位 + 连续组起止」记录签到 / 签退终态。 */
data class SeatAttendanceRecord(
    val date: LocalDate,
    val seat: String,
    val groupStartMinute: Int,
    val groupEndMinute: Int,
    val checkInStatus: CheckInStatus = CheckInStatus.NOT_YET_WINDOW,
    val checkOutStatus: CheckOutStatus = CheckOutStatus.NOT_DUE,
) {
    fun matches(group: SeatAttendanceGroup): Boolean =
        date == group.date &&
            seat == group.seat &&
            groupStartMinute == group.startMinute &&
            groupEndMinute == group.endMinute

    companion object {
        fun of(
            group: SeatAttendanceGroup,
            checkInStatus: CheckInStatus = group.checkInStatus,
            checkOutStatus: CheckOutStatus = group.checkOutStatus,
        ): SeatAttendanceRecord = SeatAttendanceRecord(
            date = group.date,
            seat = group.seat,
            groupStartMinute = group.startMinute,
            groupEndMinute = group.endMinute,
            checkInStatus = checkInStatus,
            checkOutStatus = checkOutStatus,
        )
    }
}

/** 签到 / 签退终态判定：已签、待核验、失败、错过都算终态，不重复排到点任务。 */
val CheckInStatus.isAttendanceTerminal: Boolean
    get() = this == CheckInStatus.CHECKED_IN ||
        this == CheckInStatus.CHECKED_IN_UNVERIFIED ||
        this == CheckInStatus.CHECK_IN_FAILED ||
        this == CheckInStatus.MISSED

val CheckOutStatus.isAttendanceTerminal: Boolean
    get() = this == CheckOutStatus.CHECKED_OUT ||
        this == CheckOutStatus.CHECKED_OUT_UNVERIFIED ||
        this == CheckOutStatus.CHECK_OUT_FAILED ||
        this == CheckOutStatus.MISSED

/**
 * 座位到点任务的唯一纯函数实现（Issue #107 阶段 2 调度块）。
 *
 * - 只处理 `status == RESERVED` 的已预约段；失败 / 计划中 / 未覆盖段不参与。
 * - 连续相邻同座（同日期、同阅览室、同座位且首尾相接）的预约段合并为一个签到组，
 *   只在组首算一次签到窗口，只在组尾算一次签退窗口。
 * - 签到窗口 = 组首开始前 20 分钟到开始后 20 分钟；签退窗口 = 组尾结束前 20 分钟到
 *   结束后 20 分钟；窗口可以跨日（0 点前后或 24 点之后）。
 * - 已签到 / 已签退 / 失败 / 错过终态不重复排；窗口已经过期但未记终态的任务也不再排
 *   （避免无限重试过期任务，状态由阶段 3 回填）。
 * - 所有时间计算都基于注入的 `now`，不读系统时钟。
 */
object SeatAttendancePlanner {

    private val CHECK_IN_MARGIN_MINUTES: Long = SeatRules.FLEX_WINDOW_MINUTES.toLong()

    /** 由已预约段推导连续组（按时间排序），并套用账本里的签到 / 签退状态。 */
    fun groups(
        segments: List<ReservationSegment>,
        attendance: List<SeatAttendanceRecord> = emptyList(),
    ): List<SeatAttendanceGroup> {
        val reserved = segments
            .filter { it.status == SegmentStatus.RESERVED }
            .sortedWith(
                compareBy<ReservationSegment> { it.date }
                    .thenBy { it.room.id }
                    .thenBy { it.seat }
                    .thenBy { it.startMinute },
            )
        val merged = mutableListOf<SeatAttendanceGroup>()
        for (segment in reserved) {
            val last = merged.lastOrNull()
            if (last != null &&
                last.date == segment.date &&
                last.room == segment.room &&
                last.seat == segment.seat &&
                last.endMinute == segment.startMinute
            ) {
                merged[merged.lastIndex] = last.copy(
                    endMinute = segment.endMinute,
                    segments = last.segments + segment,
                )
            } else {
                merged += SeatAttendanceGroup(
                    date = segment.date,
                    room = segment.room,
                    seat = segment.seat,
                    startMinute = segment.startMinute,
                    endMinute = segment.endMinute,
                    segments = listOf(segment),
                )
            }
        }
        return merged.map { group ->
            val record = attendance.lastOrNull { it.matches(group) }
            if (record == null) {
                group
            } else {
                group.copy(
                    checkInStatus = record.checkInStatus,
                    checkOutStatus = record.checkOutStatus,
                )
            }
        }
    }

    /** 下一次需要执行的签到 / 签退动作；没有待执行动作（无预约、全部终态、窗口都过期）返回 null。 */
    fun nextAction(
        segments: List<ReservationSegment>,
        attendance: List<SeatAttendanceRecord> = emptyList(),
        now: LocalDateTime,
    ): SeatAttendanceAction? {
        val groups = groups(segments, attendance)
        if (groups.isEmpty()) return null
        val candidates = mutableListOf<SeatAttendanceAction>()
        for (group in groups) {
            val dayStart = group.date.atStartOfDay()
            if (!group.checkInStatus.isAttendanceTerminal) {
                val action = actionFor(
                    kind = SeatAttendanceActionKind.CHECK_IN,
                    group = group,
                    anchorSegment = group.segments.first(),
                    windowStart = dayStart.plusMinutes(group.startMinute - CHECK_IN_MARGIN_MINUTES),
                    windowEnd = dayStart.plusMinutes(group.startMinute + CHECK_IN_MARGIN_MINUTES),
                    now = now,
                )
                if (action != null) candidates += action
            }
            if (!group.checkOutStatus.isAttendanceTerminal) {
                val action = actionFor(
                    kind = SeatAttendanceActionKind.CHECK_OUT,
                    group = group,
                    anchorSegment = group.segments.last(),
                    windowStart = dayStart.plusMinutes(group.endMinute - CHECK_IN_MARGIN_MINUTES),
                    windowEnd = dayStart.plusMinutes(group.endMinute + CHECK_IN_MARGIN_MINUTES),
                    now = now,
                )
                if (action != null) candidates += action
            }
        }
        return candidates.sortedWith(
            compareBy<SeatAttendanceAction> { it.triggerAt }
                .thenBy { if (it.kind == SeatAttendanceActionKind.CHECK_IN) 0 else 1 }
                .thenBy { it.group.date }
                .thenBy { it.group.startMinute }
                .thenBy { it.group.seat },
        ).firstOrNull()
    }

    private fun actionFor(
        kind: SeatAttendanceActionKind,
        group: SeatAttendanceGroup,
        anchorSegment: ReservationSegment,
        windowStart: LocalDateTime,
        windowEnd: LocalDateTime,
        now: LocalDateTime,
    ): SeatAttendanceAction? {
        if (now.isAfter(windowEnd)) return null
        val open = !now.isBefore(windowStart)
        return SeatAttendanceAction(
            kind = kind,
            group = group,
            anchorSegment = anchorSegment,
            windowStart = windowStart,
            windowEnd = windowEnd,
            triggerAt = if (open) now else windowStart,
            windowOpen = open,
        )
    }

    /** 纯时间工具：把某天日期与分钟数（可越界 0..1440）换算成墙钟时刻（跨日安全）。 */
    fun minuteOfDay(date: LocalDate, minute: Int): LocalDateTime =
        LocalDateTime.of(date, LocalTime.MIDNIGHT).plusMinutes(minute.toLong())
}
