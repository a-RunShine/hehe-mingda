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
    val checkInRetryAt: LocalDateTime? = null,
    val checkOutRetryAt: LocalDateTime? = null,
    val checkInAlerted: Boolean = false,
    val checkOutAlerted: Boolean = false,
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
    val checkInDetail: String? = null,
    val checkOutDetail: String? = null,
    val checkInRetryAt: LocalDateTime? = null,
    val checkOutRetryAt: LocalDateTime? = null,
    val checkInAlerted: Boolean = false,
    /** 该连续组的「已错过签到」终态提醒是否已发过（与失败 / 待核验提醒分开计，避免终态被前序告警吞掉）。 */
    val checkInMissedAlerted: Boolean = false,
    val checkOutAlerted: Boolean = false,
    val roomId: Int? = null,
) {
    fun matches(group: SeatAttendanceGroup): Boolean =
        (roomId == null || roomId == group.room.id) &&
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
            roomId = group.room.id,
            seat = group.seat,
            groupStartMinute = group.startMinute,
            groupEndMinute = group.endMinute,
            checkInStatus = checkInStatus,
            checkOutStatus = checkOutStatus,
        )
    }
}

/**
 * 页面只读投影：每个连续组的当前签到 / 签退状态与下一次自动动作提示。
 *
 * 由核心纯逻辑算好文案，页面只渲染，不自己算窗口或合并规则。
 */
data class SeatAttendanceGroupView(
    val date: LocalDate,
    val seat: String,
    val startMinute: Int,
    val endMinute: Int,
    val timeRangeText: String,
    val segmentCount: Int,
    val checkInStatus: CheckInStatus,
    val checkOutStatus: CheckOutStatus,
    val checkInLabel: String,
    val checkOutLabel: String,
    val statusLabel: String,
    val detail: String?,
    val nextActionText: String?,
    val needsAttention: Boolean,
    val roomId: Int? = null,
    /** 现在处于可签到窗口内且这笔预约还需要签到：页面只据此决定是否显示「立即签到」。 */
    val canCheckInNow: Boolean = false,
) {
    val checkInReferenceWindow: MinuteWindow get() = attendanceReferenceWindow(startMinute)
    val checkOutReferenceWindow: MinuteWindow get() = attendanceReferenceWindow(endMinute)

    /** 手册「立即签到」入口的定位对象；[canCheckInNow] 为 false 时为 null。 */
    fun checkInTarget(): SeatCheckInTarget? = if (!canCheckInNow) null else SeatCheckInTarget(
        date = date,
        roomId = roomId,
        seat = seat,
        groupStartMinute = startMinute,
        groupEndMinute = endMinute,
    )
}

internal fun attendanceReferenceWindow(minute: Int) =
    MinuteWindow(minute - SeatRules.FLEX_WINDOW_MINUTES, minute + SeatRules.FLEX_WINDOW_MINUTES)


/** 签到 / 签退终态判定：已签、待核验、失败、错过都算终态，不重复排到点任务。 */
val CheckInStatus.isAttendanceTerminal: Boolean
    get() = this == CheckInStatus.OFFICIAL_ACTION_REQUIRED || this == CheckInStatus.STATUS_UNKNOWN ||
        this == CheckInStatus.CHECKED_IN ||
        this == CheckInStatus.CHECKED_IN_UNVERIFIED ||
        this == CheckInStatus.CHECK_IN_FAILED ||
        this == CheckInStatus.MISSED

val CheckOutStatus.isAttendanceTerminal: Boolean
    get() = this == CheckOutStatus.OFFICIAL_ACTION_REQUIRED || this == CheckOutStatus.STATUS_UNKNOWN ||
        this == CheckOutStatus.CHECKED_OUT ||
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
 *   （避免无限重试过期任务，由 `advanceAttendance` 的检查点补记 MISSED）。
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
                !segment.reserveId.isNullOrBlank() &&
                last.segments.last().reserveId == segment.reserveId &&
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
            val record = matchingRecord(attendance, group, merged)
            if (record == null) {
                group
            } else {
                group.copy(
                    checkInStatus = record.checkInStatus,
                    checkOutStatus = record.checkOutStatus,
                    checkInRetryAt = record.checkInRetryAt,
                    checkOutRetryAt = record.checkOutRetryAt,
                    checkInAlerted = record.checkInAlerted,
                    checkOutAlerted = record.checkOutAlerted,
                )
            }
        }
    }

    internal fun matchingRecord(
        records: List<SeatAttendanceRecord>,
        group: SeatAttendanceGroup,
        groups: List<SeatAttendanceGroup>,
    ): SeatAttendanceRecord? = records.lastOrNull { it.roomId != null && it.matches(group) }
        ?: records.lastOrNull { legacy ->
            legacy.roomId == null && legacy.matches(group) && groups.count { legacy.matches(it) } == 1
        }?.let { legacy ->
            // Old versions sometimes saved success despite a failed list verification. Never promote that to official evidence.
            legacy.copy(
                checkInStatus = if (legacy.checkInStatus == CheckInStatus.CHECKED_IN && !legacy.checkInDetail.isNullOrBlank())
                    CheckInStatus.CHECKED_IN_UNVERIFIED else legacy.checkInStatus,
                checkOutStatus = if (legacy.checkOutStatus == CheckOutStatus.CHECKED_OUT && !legacy.checkOutDetail.isNullOrBlank())
                    CheckOutStatus.CHECKED_OUT_UNVERIFIED else legacy.checkOutStatus,
            )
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
            val checkInEligible = !group.checkInStatus.isAttendanceTerminal ||
                (group.checkInRetryAt != null && group.checkInStatus in setOf(CheckInStatus.CHECKED_IN_UNVERIFIED,
                    CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN))
            if (checkInEligible) {
                val action = actionFor(
                    kind = SeatAttendanceActionKind.CHECK_IN,
                    group = group,
                    anchorSegment = group.segments.first(),
                    windowStart = dayStart.plusMinutes(group.startMinute - CHECK_IN_MARGIN_MINUTES),
                    windowEnd = dayStart.plusMinutes(group.startMinute + CHECK_IN_MARGIN_MINUTES),
                    now = now,
                    retryAt = group.checkInRetryAt,
                )
                if (action != null) candidates += action
            }
            val checkOutEligible = !group.checkOutStatus.isAttendanceTerminal ||
                (group.checkOutRetryAt != null && group.checkOutStatus in setOf(CheckOutStatus.CHECKED_OUT_UNVERIFIED,
                    CheckOutStatus.OFFICIAL_ACTION_REQUIRED, CheckOutStatus.STATUS_UNKNOWN))
            if (checkOutEligible) {
                val action = actionFor(
                    kind = SeatAttendanceActionKind.CHECK_OUT,
                    group = group,
                    anchorSegment = group.segments.last(),
                    windowStart = dayStart.plusMinutes(group.endMinute - CHECK_IN_MARGIN_MINUTES),
                    windowEnd = dayStart.plusMinutes(group.endMinute + CHECK_IN_MARGIN_MINUTES),
                    now = now,
                    retryAt = group.checkOutRetryAt,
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
        retryAt: LocalDateTime?,
    ): SeatAttendanceAction? {
        if (now.isAfter(windowEnd)) return null
        if (retryAt != null && retryAt.isAfter(windowEnd)) return null
        val effectiveStart = if (retryAt != null && retryAt.isAfter(windowStart)) retryAt else windowStart
        val open = !now.isBefore(effectiveStart)
        return SeatAttendanceAction(
            kind = kind,
            group = group,
            anchorSegment = anchorSegment,
            windowStart = windowStart,
            windowEnd = windowEnd,
            triggerAt = if (open) now else effectiveStart,
            windowOpen = open,
        )
    }

    /**
     * 前台 / 服务检查点是否需要拉起一次到点推进（只读纯判断）：
     * - 有窗口已开放（或重试已到点）的待执行动作；
     * - 有窗口已经过期但还没记终态（含待核验待收口）的签到 / 签退，需要补记 MISSED 或提醒。
     */
    fun needsAttention(
        segments: List<ReservationSegment>,
        attendance: List<SeatAttendanceRecord> = emptyList(),
        now: LocalDateTime,
    ): Boolean {
        val next = nextAction(segments, attendance, now)
        if (next != null && next.windowOpen) return true
        for (group in groups(segments, attendance)) {
            val dayStart = group.date.atStartOfDay()
            val checkInEnd = dayStart.plusMinutes(group.startMinute + CHECK_IN_MARGIN_MINUTES)
            val checkOutEnd = dayStart.plusMinutes(group.endMinute + CHECK_IN_MARGIN_MINUTES)
            val checkInStart = dayStart.plusMinutes(group.startMinute - CHECK_IN_MARGIN_MINUTES)
            val inWindow = !now.isBefore(checkInStart) && !now.isAfter(checkInEnd)
            if (inWindow && group.checkInStatus in setOf(CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN)) {
                return true
            }
            if (!group.checkInStatus.isAttendanceTerminal && now.isAfter(checkInEnd)) return true
            if (!group.checkOutStatus.isAttendanceTerminal && now.isAfter(checkOutEnd)) return true
            if (group.checkInStatus == CheckInStatus.CHECKED_IN_UNVERIFIED &&
                now.isAfter(checkInEnd) &&
                (group.checkInRetryAt != null || !group.checkInAlerted)
            ) {
                return true
            }
            if (group.checkOutStatus == CheckOutStatus.CHECKED_OUT_UNVERIFIED &&
                now.isAfter(checkOutEnd) &&
                (group.checkOutRetryAt != null || !group.checkOutAlerted)
            ) {
                return true
            }
        }
        return false
    }

    /** 页面只读投影：每个连续组的状态与下一次自动动作提示（页面不重算窗口 / 合并规则）。 */
    fun project(
        segments: List<ReservationSegment>,
        attendance: List<SeatAttendanceRecord> = emptyList(),
        now: LocalDateTime,
    ): List<SeatAttendanceGroupView> {
        val groups = groups(segments, attendance)
        return groups.map { group ->
            val record = matchingRecord(attendance, group, groups)
            val dayStart = group.date.atStartOfDay()
            val checkInStart = dayStart.plusMinutes(group.startMinute - CHECK_IN_MARGIN_MINUTES)
            val checkInEnd = dayStart.plusMinutes(group.startMinute + CHECK_IN_MARGIN_MINUTES)
            val checkOutStart = dayStart.plusMinutes(group.endMinute - CHECK_IN_MARGIN_MINUTES)
            val checkOutEnd = dayStart.plusMinutes(group.endMinute + CHECK_IN_MARGIN_MINUTES)
            val effectiveIn = effectiveCheckIn(group.checkInStatus, now, checkInStart, checkInEnd)
            val effectiveOut = effectiveCheckOut(group.checkOutStatus, now, checkOutStart, checkOutEnd)
            val statusLabel = overallLabel(effectiveIn, effectiveOut)
            val detail = listOfNotNull(
                record?.checkInDetail?.takeIf { it.isNotBlank() },
                record?.checkOutDetail?.takeIf { it.isNotBlank() },
            ).joinToString("；").ifBlank { null }
            val nextText = nextActionText(group, record, effectiveIn, effectiveOut, now)
            val attention = effectiveIn in setOf(CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN) ||
                effectiveOut in setOf(CheckOutStatus.OFFICIAL_ACTION_REQUIRED, CheckOutStatus.STATUS_UNKNOWN) ||
                effectiveIn == CheckInStatus.CHECK_IN_FAILED ||
                effectiveOut == CheckOutStatus.CHECK_OUT_FAILED ||
                effectiveIn == CheckInStatus.MISSED ||
                effectiveOut == CheckOutStatus.MISSED ||
                effectiveIn == CheckInStatus.CHECKED_IN_UNVERIFIED ||
                effectiveOut == CheckOutStatus.CHECKED_OUT_UNVERIFIED ||
                effectiveIn == CheckInStatus.WINDOW_OPEN ||
                effectiveOut == CheckOutStatus.WINDOW_OPEN
            val inWindow = !now.isBefore(checkInStart) && !now.isAfter(checkInEnd)
            val canCheckInNow = inWindow && when (group.checkInStatus) {
                CheckInStatus.CHECKED_IN,
                CheckInStatus.CHECKED_IN_UNVERIFIED,
                CheckInStatus.CHECK_IN_FAILED,
                CheckInStatus.MISSED,
                -> false
                else -> true
            }
            SeatAttendanceGroupView(
                date = group.date,
                seat = group.seat,
                startMinute = group.startMinute,
                endMinute = group.endMinute,
                timeRangeText = "${SeatRules.formatMinute(group.startMinute)}–${SeatRules.formatMinute(group.endMinute)}",
                segmentCount = group.segments.size,
                checkInStatus = effectiveIn,
                checkOutStatus = effectiveOut,
                checkInLabel = effectiveIn.label,
                checkOutLabel = effectiveOut.label,
                statusLabel = statusLabel,
                detail = detail,
                nextActionText = nextText,
                needsAttention = attention,
                roomId = group.room.id,
                canCheckInNow = canCheckInNow,
            )
        }
    }

    private fun effectiveCheckIn(
        stored: CheckInStatus,
        now: LocalDateTime,
        windowStart: LocalDateTime,
        windowEnd: LocalDateTime,
    ): CheckInStatus = when {
        stored.isAttendanceTerminal -> stored
        now.isAfter(windowEnd) -> CheckInStatus.STATUS_UNKNOWN
        !now.isBefore(windowStart) -> CheckInStatus.WINDOW_OPEN
        else -> CheckInStatus.NOT_YET_WINDOW
    }

    private fun effectiveCheckOut(
        stored: CheckOutStatus,
        now: LocalDateTime,
        windowStart: LocalDateTime,
        windowEnd: LocalDateTime,
    ): CheckOutStatus = when {
        stored.isAttendanceTerminal -> stored
        now.isAfter(windowEnd) -> CheckOutStatus.STATUS_UNKNOWN
        !now.isBefore(windowStart) -> CheckOutStatus.WINDOW_OPEN
        else -> CheckOutStatus.NOT_DUE
    }

    private fun overallLabel(checkIn: CheckInStatus, checkOut: CheckOutStatus): String = when {
        checkOut == CheckOutStatus.CHECKED_OUT -> "校方显示已结束"
        checkIn == CheckInStatus.OFFICIAL_ACTION_REQUIRED || checkIn == CheckInStatus.STATUS_UNKNOWN -> checkIn.label
        checkOut == CheckOutStatus.OFFICIAL_ACTION_REQUIRED || checkOut == CheckOutStatus.STATUS_UNKNOWN -> checkOut.label
        checkIn == CheckInStatus.CHECK_IN_FAILED -> "签到失败"
        checkIn == CheckInStatus.MISSED -> "已错过签到"
        checkIn == CheckInStatus.CHECKED_IN_UNVERIFIED -> "签到结果待核验"
        checkOut == CheckOutStatus.CHECK_OUT_FAILED -> "签退失败"
        checkOut == CheckOutStatus.MISSED -> "已错过签退"
        checkOut == CheckOutStatus.CHECKED_OUT_UNVERIFIED -> "签退结果待核验"
        checkIn == CheckInStatus.CHECKED_IN -> "已签到"
        checkIn == CheckInStatus.WINDOW_OPEN -> "签到窗口开放"
        checkOut == CheckOutStatus.WINDOW_OPEN -> "签退窗口开放"
        else -> "待履约"
    }

    private fun nextActionText(
        group: SeatAttendanceGroup,
        record: SeatAttendanceRecord?,
        checkIn: CheckInStatus,
        checkOut: CheckOutStatus,
        now: LocalDateTime,
    ): String? {
        val dayStart = group.date.atStartOfDay()
        val inStart = dayStart.plusMinutes(group.startMinute - CHECK_IN_MARGIN_MINUTES)
        val inEnd = dayStart.plusMinutes(group.startMinute + CHECK_IN_MARGIN_MINUTES)
        val outStart = dayStart.plusMinutes(group.endMinute - CHECK_IN_MARGIN_MINUTES)
        val outEnd = dayStart.plusMinutes(group.endMinute + CHECK_IN_MARGIN_MINUTES)
        if (checkOut == CheckOutStatus.CHECKED_OUT) return null
        if (checkIn == CheckInStatus.CHECKED_IN_UNVERIFIED) return "签到请求已提交，窗口内继续核验校方记录"
        if (checkIn in setOf(CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN)) {
            return "点「立即签到」重试，或按学习通提示处理"
        }
        if (!checkIn.isAttendanceTerminal && !now.isAfter(inEnd)) {
            val at = record?.checkInRetryAt ?: inStart
            return if (now.isBefore(inStart)) {
                "将于 ${dateTimeText(at)} 自动签到（窗口 ${windowText(inStart, inEnd)}）"
            } else {
                "正在自动签到，稍后重试（窗口 ${windowText(inStart, inEnd)}）"
            }
        }
        if (checkOut in setOf(CheckOutStatus.OFFICIAL_ACTION_REQUIRED, CheckOutStatus.STATUS_UNKNOWN,
                CheckOutStatus.CHECKED_OUT_UNVERIFIED)) return "请查看学习通签退状态"
        if (!checkOut.isAttendanceTerminal && !now.isAfter(outEnd)) {
            val at = record?.checkOutRetryAt ?: outStart
            return "本机签退提醒：${dateTimeText(at)}（${windowText(outStart, outEnd)}；以学习通为准）"
        }
        return null
    }

    private fun windowText(start: LocalDateTime, end: LocalDateTime): String =
        "${SeatRules.formatMinute(start.hour * 60 + start.minute)}–" +
            SeatRules.formatMinute(end.hour * 60 + end.minute)

    private fun dateTimeText(value: LocalDateTime): String =
        "${value.monthValue} 月 ${value.dayOfMonth} 日 " +
            "${two(value.hour)}:${two(value.minute)}"

    private fun two(value: Int): String = if (value < 10) "0$value" else value.toString()

    /** 纯时间工具：把某天日期与分钟数（可越界 0..1440）换算成墙钟时刻（跨日安全）。 */
    fun minuteOfDay(date: LocalDate, minute: Int): LocalDateTime =
        LocalDateTime.of(date, LocalTime.MIDNIGHT).plusMinutes(minute.toLong())
}
