package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 连续预约组的统一身份（#116 S10）：避免 `(date, roomId, seat, startMinute, endMinute)`
 * 在记录、目标、视图与匹配逻辑之间重复成组与散落比对。
 *
 * `roomId == null` 或 `0`（官方记录缺 roomId 时的占位）仅在与另一侧比较时视作通配。
 */
data class SeatGroupIdentity(
    val date: LocalDate,
    val roomId: Int?,
    val seat: String,
    val startMinute: Int,
    val endMinute: Int,
) {
    private fun roomMatches(otherRoomId: Int?): Boolean {
        val a = roomId?.takeIf { it > 0 }
        val b = otherRoomId?.takeIf { it > 0 }
        return a == null || b == null || a == b
    }

    fun matches(other: SeatGroupIdentity): Boolean =
        date == other.date &&
            roomMatches(other.roomId) &&
            seat == other.seat &&
            startMinute == other.startMinute &&
            endMinute == other.endMinute

    fun matches(group: SeatAttendanceGroup): Boolean =
        matches(group.identity)

    fun contains(segment: ReservationSegment): Boolean =
        date == segment.date &&
            roomMatches(segment.room.id) &&
            seat == segment.seat &&
            segment.startMinute >= startMinute &&
            segment.endMinute <= endMinute

    companion object {
        fun ofSegment(segment: ReservationSegment): SeatGroupIdentity = SeatGroupIdentity(
            date = segment.date,
            roomId = segment.room.id.takeIf { it > 0 },
            seat = segment.seat,
            startMinute = segment.startMinute,
            endMinute = segment.endMinute,
        )
    }
}

/** 墙钟时间窗（#116 S6）：集中计算 `±FLEX_WINDOW_MINUTES` 弹性窗口，杜绝重复算术。 */
data class SeatTimeWindow(
    val start: LocalDateTime,
    val end: LocalDateTime,
) {
    /** 传入时刻尚未到达窗口起点（`now < start`）。 */
    fun isPending(now: LocalDateTime): Boolean = now.isBefore(start)

    /** 传入时刻已经超过窗口终点（`now > end`）。 */
    fun isExpired(now: LocalDateTime): Boolean = now.isAfter(end)

    operator fun contains(now: LocalDateTime): Boolean = !isPending(now) && !isExpired(now)

    fun formatClock(): String =
        "${SeatRules.formatMinute(start.hour * 60 + start.minute)}–" +
            SeatRules.formatMinute(end.hour * 60 + end.minute)
}

/** 页面「立即签到」指向的连续组（由核心投影给出，页面不自己算）。 */
data class SeatCheckInTarget(
    val date: LocalDate,
    val roomId: Int?,
    val seat: String,
    val groupStartMinute: Int,
    val groupEndMinute: Int,
) {
    val identity: SeatGroupIdentity
        get() = SeatGroupIdentity(date, roomId, seat, groupStartMinute, groupEndMinute)
}

/**
 * 手动「立即签到」的显式结果（#116 S2）。
 *
 * 按类型区分会话过期、风控验证、可重试失败、终态拒绝/失败与窗口外，页面与测试按类型分支，
 * 不靠中文文案猜测失败原因。
 */
sealed interface SeatManualCheckInOutcome {
    val message: String

    data class CheckedIn(
        val date: LocalDate,
        val seat: String,
        val timeRange: String,
        override val message: String,
    ) : SeatManualCheckInOutcome

    data class Unverified(
        val date: LocalDate,
        val seat: String,
        val timeRange: String,
        override val message: String,
    ) : SeatManualCheckInOutcome

    /** 超星会话失效 / 过期：提示重新登录，保留窗口内恢复机会。 */
    data class SessionExpired(
        val date: LocalDate,
        val seat: String,
        val timeRange: String,
        override val message: String,
    ) : SeatManualCheckInOutcome

    /** 遇到验证码 / 风控或安全校验：需打开学习通处理后再试。 */
    data class RiskBlocked(
        val date: LocalDate,
        val seat: String,
        val timeRange: String,
        override val message: String,
    ) : SeatManualCheckInOutcome

    /** 窗口内可重试的失败（未到时间、网络波动、未知业务拒绝等）：按钮保持可用。 */
    data class RetryableFailed(
        val date: LocalDate,
        val seat: String,
        val timeRange: String,
        override val message: String,
        val retryAt: LocalDateTime? = null,
    ) : SeatManualCheckInOutcome

    /** 终态失败或环境错误（已取消、不存在、已过期、账本损坏、无签到通道）。 */
    data class Failed(
        val date: LocalDate?,
        val seat: String?,
        val timeRange: String?,
        val reason: String,
    ) : SeatManualCheckInOutcome {
        override val message: String
            get() = listOfNotNull(
                date?.let { "${it.monthValue} 月 ${it.dayOfMonth} 日" },
                seat?.let { "$it 号" },
                timeRange,
                reason,
            ).joinToString(" · ")
    }

    data class OutOfWindow(
        val date: LocalDate?,
        val seat: String?,
        val timeRange: String?,
        override val message: String,
    ) : SeatManualCheckInOutcome

    data class NotNeeded(override val message: String) : SeatManualCheckInOutcome

    data class Busy(override val message: String = "正在签到中，请稍候") : SeatManualCheckInOutcome
}

/** 到点任务的种类：签到或签退。 */
enum class SeatAttendanceActionKind(val label: String) {
    CHECK_IN("签到"),
    CHECK_OUT("签退"),
}

/**
 * 某个连续坐在同一座位上的时间组（相邻同座已预约段合并后的结果）。
 *
 * 签到只在组首执行一次；签退只在组尾执行一次。状态来自账本或只读快照里的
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
) {
    val identity: SeatGroupIdentity
        get() = SeatGroupIdentity(date, room.id.takeIf { it > 0 }, seat, startMinute, endMinute)
}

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

/** 账本 / 快照里持久化的到点任务状态：按「日期 + 阅览室 + 座位 + 连续组起止」记录签到 / 签退状态。 */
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
    val identity: SeatGroupIdentity
        get() = SeatGroupIdentity(date, roomId, seat, groupStartMinute, groupEndMinute)

    fun matches(group: SeatAttendanceGroup): Boolean =
        identity.matches(group)

    companion object {
        fun of(
            group: SeatAttendanceGroup,
            checkInStatus: CheckInStatus = group.checkInStatus,
            checkOutStatus: CheckOutStatus = group.checkOutStatus,
        ): SeatAttendanceRecord = SeatAttendanceRecord(
            date = group.date,
            roomId = group.room.id.takeIf { it > 0 },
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
    val identity: SeatGroupIdentity
        get() = SeatGroupIdentity(date, roomId, seat, startMinute, endMinute)

    val checkInReferenceWindow: MinuteWindow get() = attendanceReferenceWindow(startMinute)
    val checkOutReferenceWindow: MinuteWindow get() = attendanceReferenceWindow(endMinute)

    /** 手动「立即签到」入口的定位对象；[canCheckInNow] 为 false 时为 null。 */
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

/** 签到是否已进入不可再自动/手动重试的最终状态（#116 S12 单一谓词来源）。 */
val CheckInStatus.isCheckInFinal: Boolean
    get() = this == CheckInStatus.CHECKED_IN ||
        this == CheckInStatus.CHECK_IN_FAILED ||
        this == CheckInStatus.MISSED

/** 签到是否允许用户手动点「立即签到」（排除终态与只需核验的待核验态）。 */
val CheckInStatus.canManualCheckIn: Boolean
    get() = !isCheckInFinal && this != CheckInStatus.CHECKED_IN_UNVERIFIED

/** 签退是否已进入最终状态。 */
val CheckOutStatus.isCheckOutFinal: Boolean
    get() = this == CheckOutStatus.CHECKED_OUT ||
        this == CheckOutStatus.CHECK_OUT_FAILED ||
        this == CheckOutStatus.MISSED

/** 签到 / 签退终态判定：已签、待核验、失败、错过都算终态，不重复排到点任务。 */
val CheckInStatus.isAttendanceTerminal: Boolean
    get() = isCheckInFinal ||
        this == CheckInStatus.OFFICIAL_ACTION_REQUIRED ||
        this == CheckInStatus.STATUS_UNKNOWN ||
        this == CheckInStatus.CHECKED_IN_UNVERIFIED

val CheckOutStatus.isAttendanceTerminal: Boolean
    get() = isCheckOutFinal ||
        this == CheckOutStatus.OFFICIAL_ACTION_REQUIRED ||
        this == CheckOutStatus.STATUS_UNKNOWN ||
        this == CheckOutStatus.CHECKED_OUT_UNVERIFIED

/**
 * 座位到点任务的唯一纯函数实现。
 *
 * - 只处理 `status == RESERVED` 的已预约段；失败 / 计划中 / 未覆盖段不参与。
 * - 连续相邻同座（同日期、同阅览室、同座位且首尾相接、同一非空预约号）合并为一个签到组，
 *   只在组首算一次签到窗口，只在组尾算一次签退窗口。
 * - 签到窗口 = 组首开始前 20 分钟到开始后 20 分钟；签退窗口 = 组尾结束前 20 分钟到
 *   结束后 20 分钟；窗口可以跨日（0 点前后或 24 点之后）。
 * - 所有时间计算都基于注入的 `now`，不读系统时钟。
 */
object SeatAttendancePlanner {

    /** 统一计算某日期某分钟的 `±FLEX_WINDOW_MINUTES` 弹性窗口（跨日安全）。 */
    fun windowFor(date: LocalDate, minute: Int): SeatTimeWindow {
        val range = attendanceReferenceWindow(minute)
        return SeatTimeWindow(
            start = minuteOfDay(date, range.startMinute),
            end = minuteOfDay(date, range.endMinute),
        )
    }

    fun checkInWindow(group: SeatAttendanceGroup): SeatTimeWindow =
        windowFor(group.date, group.startMinute)

    fun checkOutWindow(group: SeatAttendanceGroup): SeatTimeWindow =
        windowFor(group.date, group.endMinute)

    /** 在核心投影结果中查找覆盖指定预约段的连续组（UI 不再重复实现匹配逻辑，#116 S9）。 */
    fun findGroupFor(
        groups: List<SeatAttendanceGroupView>,
        segment: ReservationSegment,
    ): SeatAttendanceGroupView? = groups.firstOrNull { it.identity.contains(segment) }

    /** 由已预约段推导连续组（按时间排序），并套用账本 / 快照里的签到 / 签退状态。 */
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
            val checkInEligible = !group.checkInStatus.isAttendanceTerminal ||
                (group.checkInRetryAt != null && group.checkInStatus in setOf(
                    CheckInStatus.CHECKED_IN_UNVERIFIED,
                    CheckInStatus.OFFICIAL_ACTION_REQUIRED,
                    CheckInStatus.STATUS_UNKNOWN,
                ))
            if (checkInEligible) {
                actionFor(
                    kind = SeatAttendanceActionKind.CHECK_IN,
                    group = group,
                    anchorSegment = group.segments.first(),
                    window = checkInWindow(group),
                    now = now,
                    retryAt = group.checkInRetryAt,
                )?.let(candidates::add)
            }
            val checkOutEligible = !group.checkOutStatus.isAttendanceTerminal ||
                (group.checkOutRetryAt != null && group.checkOutStatus in setOf(
                    CheckOutStatus.CHECKED_OUT_UNVERIFIED,
                    CheckOutStatus.OFFICIAL_ACTION_REQUIRED,
                    CheckOutStatus.STATUS_UNKNOWN,
                ))
            if (checkOutEligible) {
                actionFor(
                    kind = SeatAttendanceActionKind.CHECK_OUT,
                    group = group,
                    anchorSegment = group.segments.last(),
                    window = checkOutWindow(group),
                    now = now,
                    retryAt = group.checkOutRetryAt,
                )?.let(candidates::add)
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
        window: SeatTimeWindow,
        now: LocalDateTime,
        retryAt: LocalDateTime?,
    ): SeatAttendanceAction? {
        if (window.isExpired(now)) return null
        if (retryAt != null && window.isExpired(retryAt)) return null
        val effectiveStart = if (retryAt != null && retryAt.isAfter(window.start)) retryAt else window.start
        val open = !now.isBefore(effectiveStart)
        return SeatAttendanceAction(
            kind = kind,
            group = group,
            anchorSegment = anchorSegment,
            windowStart = window.start,
            windowEnd = window.end,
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
            val inWindow = checkInWindow(group)
            val outWindow = checkOutWindow(group)
            if (now in inWindow && group.checkInStatus in setOf(CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN)) {
                return true
            }
            if (!group.checkInStatus.isAttendanceTerminal && inWindow.isExpired(now)) return true
            if (!group.checkOutStatus.isAttendanceTerminal && outWindow.isExpired(now)) return true
            if (group.checkInStatus == CheckInStatus.CHECKED_IN_UNVERIFIED &&
                inWindow.isExpired(now) &&
                (group.checkInRetryAt != null || !group.checkInAlerted)
            ) {
                return true
            }
            if (group.checkOutStatus == CheckOutStatus.CHECKED_OUT_UNVERIFIED &&
                outWindow.isExpired(now) &&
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
            val inWindow = checkInWindow(group)
            val outWindow = checkOutWindow(group)
            val effectiveIn = effectiveCheckIn(group.checkInStatus, now, inWindow)
            val effectiveOut = effectiveCheckOut(group.checkOutStatus, now, outWindow)
            val statusLabel = overallLabel(effectiveIn, effectiveOut)
            val detail = listOfNotNull(
                record?.checkInDetail?.takeIf { it.isNotBlank() },
                record?.checkOutDetail?.takeIf { it.isNotBlank() },
            ).joinToString("；").ifBlank { null }
            val nextText = nextActionText(group, record, effectiveIn, effectiveOut, inWindow, outWindow, now)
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
            val canCheckInNow = now in inWindow && group.checkInStatus.canManualCheckIn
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
                roomId = group.room.id.takeIf { it > 0 },
                canCheckInNow = canCheckInNow,
            )
        }
    }

    private fun effectiveCheckIn(
        stored: CheckInStatus,
        now: LocalDateTime,
        window: SeatTimeWindow,
    ): CheckInStatus = when {
        stored.isAttendanceTerminal -> stored
        window.isExpired(now) -> CheckInStatus.STATUS_UNKNOWN
        !window.isPending(now) -> CheckInStatus.WINDOW_OPEN
        else -> CheckInStatus.NOT_YET_WINDOW
    }

    private fun effectiveCheckOut(
        stored: CheckOutStatus,
        now: LocalDateTime,
        window: SeatTimeWindow,
    ): CheckOutStatus = when {
        stored.isAttendanceTerminal -> stored
        window.isExpired(now) -> CheckOutStatus.STATUS_UNKNOWN
        !window.isPending(now) -> CheckOutStatus.WINDOW_OPEN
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
        checkOut == CheckOutStatus.WINDOW_OPEN -> "已到本机签退提醒时间"
        checkIn == CheckInStatus.CHECKED_IN -> "已签到"
        checkIn == CheckInStatus.WINDOW_OPEN -> "签到窗口开放"
        else -> "待履约"
    }

    private fun nextActionText(
        group: SeatAttendanceGroup,
        record: SeatAttendanceRecord?,
        checkIn: CheckInStatus,
        checkOut: CheckOutStatus,
        inWindow: SeatTimeWindow,
        outWindow: SeatTimeWindow,
        now: LocalDateTime,
    ): String? {
        if (checkOut == CheckOutStatus.CHECKED_OUT) return null
        if (checkIn == CheckInStatus.CHECKED_IN_UNVERIFIED) return "签到请求已提交，窗口内继续核验校方记录"
        if (checkIn in setOf(CheckInStatus.OFFICIAL_ACTION_REQUIRED, CheckInStatus.STATUS_UNKNOWN)) {
            return if (inWindow.isExpired(now)) {
                "签到窗口已过，请核对学习通状态"
            } else {
                "点「立即签到」重试，或按学习通提示处理"
            }
        }
        if (!checkIn.isAttendanceTerminal && !inWindow.isExpired(now)) {
            val retryAt = record?.checkInRetryAt
            val at = retryAt ?: inWindow.start
            return when {
                inWindow.isPending(now) ->
                    "将于 ${dateTimeText(at)} 自动签到（窗口 ${inWindow.formatClock()}）"
                retryAt != null ->
                    "将于 ${dateTimeText(retryAt)} 重试自动签到（窗口 ${inWindow.formatClock()}）"
                else ->
                    "正在自动签到，稍后重试（窗口 ${inWindow.formatClock()}）"
            }
        }
        if (checkOut in setOf(
                CheckOutStatus.OFFICIAL_ACTION_REQUIRED,
                CheckOutStatus.STATUS_UNKNOWN,
                CheckOutStatus.CHECKED_OUT_UNVERIFIED,
            )
        ) return "请查看学习通签退状态"
        if (!checkOut.isAttendanceTerminal && !outWindow.isExpired(now)) {
            val at = record?.checkOutRetryAt ?: outWindow.start
            return "本机签退提醒：${dateTimeText(at)}（${outWindow.formatClock()}；以学习通为准）"
        }
        return null
    }

    private fun dateTimeText(value: LocalDateTime): String =
        "${value.monthValue} 月 ${value.dayOfMonth} 日 " +
            "${two(value.hour)}:${two(value.minute)}"

    private fun two(value: Int): String = if (value < 10) "0$value" else value.toString()

    /** 纯时间工具：把某天日期与分钟数（可越界 0..1440）换算成墙钟时刻（跨日安全）。 */
    fun minuteOfDay(date: LocalDate, minute: Int): LocalDateTime =
        LocalDateTime.of(date, LocalTime.MIDNIGHT).plusMinutes(minute.toLong())
}
