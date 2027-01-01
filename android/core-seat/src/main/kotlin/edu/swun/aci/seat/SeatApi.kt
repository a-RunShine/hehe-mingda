package edu.swun.aci.seat

import java.time.LocalDate

/** 只读查询请求：阅览室 + 日期 + 需要查询的候选座位。 */
data class SeatDayRequest(
    val roomId: Int,
    val date: LocalDate,
    val candidateSeats: List<String>,
)

/**
 * 只读座位接口的显式结果分类。
 *
 * 调用方按类型决定「重试、重新登录还是放弃」，不依赖异常文本，也不把不同失败压成一个布尔值。
 */
sealed interface SeatReadResult {
    /** 成功拿到候选座位的可用性（只含请求里出现过的座位）。 */
    data class Success(
        val roomId: Int,
        val date: LocalDate,
        val availabilities: List<SeatAvailability>,
    ) : SeatReadResult

    /** 超星会话缺失 / 过期：需要重新走 App 内登录。 */
    data class SessionExpired(val message: String) : SeatReadResult

    /** 站点返回业务错误或响应无法解析（[code] 为 null 表示响应体不可解析）。 */
    data class BusinessError(val code: String? = null, val message: String) : SeatReadResult

    /** 网络层失败（连接失败 / 超时 / IO）。 */
    data class TransportFailed(val message: String) : SeatReadResult
}

/** 服务端「我的预约」列表里的一条记录（字段缺失保持 null，由匹配规则保守判定）。 */
data class SeatReservationRecord(
    val reserveId: String?,
    val seat: String?,
    val startMinute: Int?,
    val endMinute: Int?,
    val date: LocalDate? = null,
    /**
     * 服务端预约状态码：0 待履约、1 学习中、2 已履约/已结束、3 暂离、5 被监督、7 已取消。
     *
     * 字段缺失或无法识别时保持 null，由签到 / 签退核验保守地判为「无法确认」。
     */
    val status: Int? = null,
    /** 阅览室 roomId；响应缺字段为 null，匹配时仍按座位号 + 时间保守比对。 */
    val roomId: Int? = null,
    /** Display-only metadata. Neither field is attendance or booking evidence. */
    val roomName: String? = null,
    val statusName: String? = null,
) {
    /** 这条记录是否足以与某个预约段比对（座位号与起止时间都必须可解析）。 */
    val isUsableForMatch: Boolean
        get() = seat != null && startMinute != null && endMinute != null && startMinute < endMinute

    /** 是否已处于「已签到」服务端状态：学习中、暂离（仍算已签到）或被监督。 */
    val isCheckedInStatus: Boolean
        get() = status == STATUS_IN_USE || status == STATUS_TEMP_LEAVE || status == STATUS_SUPERVISED

    /** 是否已处于「已签退 / 已结束」服务端状态。 */
    val isFinishedStatus: Boolean get() = status == STATUS_FINISHED

    /** 是否已取消。 */
    val isCancelledStatus: Boolean get() = status == STATUS_CANCELLED

    /** 服务端状态的中文说明（用于核验失败的提示，不编造未知状态）。 */
    val statusLabel: String
        get() = when (status) {
            STATUS_PENDING -> "待履约"
            STATUS_IN_USE -> "学习中"
            STATUS_FINISHED -> "已履约/已结束"
            STATUS_TEMP_LEAVE -> "暂离"
            STATUS_SUPERVISED -> "被监督"
            STATUS_CANCELLED -> "已取消"
            else -> "未知"
        }

    fun matches(segment: ReservationSegment): Boolean {
        if (!isUsableForMatch) return false
        if (date != null && date != segment.date) return false
        if (roomId != null && roomId != segment.room.id) return false
        val recordSeat = SeatNumbers.normalizeOrNull(seat.orEmpty()) ?: seat.orEmpty().trim()
        if (recordSeat != segment.seat) return false
        val start = startMinute ?: return false
        val end = endMinute ?: return false
        // 时间有重叠即视为同一预约（服务端可能把连续段合并成一条展示）。
        return start < segment.endMinute && end > segment.startMinute
    }

    companion object {
        const val STATUS_PENDING: Int = 0
        const val STATUS_IN_USE: Int = 1
        const val STATUS_FINISHED: Int = 2
        const val STATUS_TEMP_LEAVE: Int = 3
        const val STATUS_SUPERVISED: Int = 5
        const val STATUS_CANCELLED: Int = 7
    }
}

/** 「我的预约」查询结果：与会话 / 传输 / 业务失败显式分类。 */
sealed interface SeatReservationsResult {
    data class Success(
        val date: LocalDate,
        val reservations: List<SeatReservationRecord>,
        /** False when the existing list request may be truncated or malformed. */
        val completePage: Boolean = true,
    ) : SeatReservationsResult

    data class SessionExpired(val message: String) : SeatReservationsResult

    data class BusinessError(val code: String? = null, val message: String) : SeatReservationsResult

    data class TransportFailed(val message: String) : SeatReservationsResult
}

/**
 * 只读座位端口。
 *
 * 阶段 1 只有 [readDay]；阶段 2 增加预约列表查询 [myReservations]，用于提交超时后
 * 先核验服务端状态、以及成功提交后补全 reserveId。写操作一律走 [SeatWritePort]。
 */
interface SeatReadPort {
    suspend fun readDay(request: SeatDayRequest): SeatReadResult

    /**
     * 整间阅览室单日可用性（五区批量路径）。真实适配器走 `room/info` 的
     * `groupedReservesMap`；默认实现退回逐座 [readDay]，只供旧测试假实现兼容。
     */
    suspend fun readAreaDay(request: SeatAreaDayRequest): RoomDayReadResult {
        val area = SeatAreas.byRoomIdOrNull(request.roomId) ?: return RoomDayReadResult.Unknown(
            AreaDayAvailability.Unknown(
                areaId = "room-${request.roomId}",
                date = request.date,
                reason = AreaUnknownReason.UNSUPPORTED,
                detail = "未知阅览室 ${request.roomId}",
            ),
        )
        val seats = area.seatNumbers
        return when (val result = readDay(SeatDayRequest(request.roomId, request.date, seats))) {
            is SeatReadResult.SessionExpired -> RoomDayReadResult.Unknown(
                AreaDayAvailability.Unknown(area.id, request.date, AreaUnknownReason.SESSION_EXPIRED, result.message),
            )
            is SeatReadResult.BusinessError -> RoomDayReadResult.Unknown(
                AreaDayAvailability.Unknown(area.id, request.date, AreaUnknownReason.BUSINESS_ERROR, result.message),
            )
            is SeatReadResult.TransportFailed -> RoomDayReadResult.Unknown(
                AreaDayAvailability.Unknown(area.id, request.date, AreaUnknownReason.TRANSPORT_FAILED, result.message),
            )
            is SeatReadResult.Success -> {
                val bySeat = result.availabilities.associateBy { it.seat }
                if (seats.any { it !in bySeat }) {
                    RoomDayReadResult.Unknown(
                        AreaDayAvailability.Unknown(
                            area.id,
                            request.date,
                            AreaUnknownReason.MISSING_FIELD,
                            "批量查询结果缺少部分座位",
                        ),
                    )
                } else {
                    val used = mutableMapOf<String, List<MinuteRange>>()
                    for (seat in seats) {
                        val available = bySeat.getValue(seat).availableSlotIndices
                        val ranges = mutableListOf<MinuteRange>()
                        var start: Int? = null
                        for (slot in 0..SeatRules.SLOT_COUNT) {
                            val blocked = slot < SeatRules.SLOT_COUNT && slot !in available
                            if (blocked) {
                                if (start == null) start = slot
                            } else if (start != null) {
                                ranges += MinuteRange(
                                    SeatRules.slotStartMinute(start),
                                    SeatRules.slotStartMinute(slot),
                                )
                                start = null
                            }
                        }
                        if (ranges.isNotEmpty()) used[seat] = ranges
                    }
                    RoomDayReadResult.Known(
                        AreaDayAvailability.Known(
                            areaId = area.id,
                            date = request.date,
                            roomId = request.roomId,
                            seatUsed = used,
                        ),
                    )
                }
            }
        }
    }

    /** 查询某日「我的预约」列表；真实契约见 [ChaoxingSeatEndpoints.reserveListUrl]。 */
    suspend fun myReservations(date: LocalDate): SeatReservationsResult

    /** The same read-only list, used before creating a new reservation (not to verify a write). */
    suspend fun reservationsForQuota(date: LocalDate): SeatReservationsResult = myReservations(date)
}

/** Availability lookup failures are not evidence that the user's calendar is empty. */
internal suspend fun SeatReadPort.safeReservationQuota(date: LocalDate): SeatReservationsResult = try {
    reservationsForQuota(date)
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (_: Exception) {
    SeatReservationsResult.TransportFailed("暂时读不到学习通预约")
}

/** 写操作结果（阶段 2 使用）。 */
sealed interface SeatWriteResult {
    data class Ok(val reserveId: String? = null) : SeatWriteResult
    data class SessionExpired(val message: String) : SeatWriteResult
    data class BusinessError(val code: String? = null, val message: String) : SeatWriteResult
    /** 传输失败 / 超时：写操作非幂等，调用方必须先核验服务端状态，绝不直接重提。 */
    data class TransportFailed(val message: String) : SeatWriteResult

    /**
     * 验证码 / 风控 / 异常安全页：不能当普通业务拒绝重试或换座。
     * 调用方必须立刻停止本轮、保留已成功段并转人工处理。
     */
    data class NeedsHuman(val code: String? = null, val message: String) : SeatWriteResult
}

/**
 * 写操作端口（提交预约 / 取消 / 签到 / 签退）。
 *
 * 核心模块的 [ChaoxingSeatWriteAdapter] 实现预约提交、取消与签到 / 签退，并复用
 * 同一套 [SeatReadPort] 做核验。
 */
interface SeatWritePort {
    suspend fun reserve(segment: ReservationSegment): SeatWriteResult
    suspend fun cancel(reserveId: String): SeatWriteResult
    suspend fun checkIn(segment: ReservationSegment): SeatWriteResult
    suspend fun checkOut(segment: ReservationSegment): SeatWriteResult
}

/**
 * 阶段 2 / 3 的自动预约与签到 / 签退编排端口（深模块接缝）。
 *
 * 调度器与页面只调这两个方法，不自己串「查余座 → 选座 → 提交 → 记账 → 通知」的步骤。
 */
interface SeatAutomation {
    /** 执行一轮 18:00 自动预约；可重复调用，由账本保证不重复提交。 */
    suspend fun runBooking(now: java.time.LocalDateTime): BookingRunOutcome

    /** 用户确认的今天方案提交；与自动预约共用并发锁与账本，不再重复提交。 */
    suspend fun submitConfirmedPlan(
        plan: DayPlan,
        now: java.time.LocalDateTime,
    ): BookingRunOutcome = BookingRunOutcome.NeedsHuman("当前不支持确认提交")

    /** 推进签到 / 签退状态到当前时刻：窗口内执行、核验、重试、记错过与通知。 */
    suspend fun advanceAttendance(
        now: java.time.LocalDateTime,
        resumeBlocked: Boolean = false,
    ): AttendanceRunOutcome

    /** 页面「立即签到」手动入口：与自动签到共用同一套执行、核验、账本、通知与串行门。 */
    suspend fun checkInNow(
        now: java.time.LocalDateTime,
        target: SeatCheckInTarget? = null,
    ): SeatManualCheckInOutcome = SeatManualCheckInOutcome.Failed(null, null, null, "当前不支持立即签到")
}

/** 一轮自动预约的结果。 */
sealed interface BookingRunOutcome {
    /** 已有一次预约提交正在进行：不排队、不重复提交。 */
    data object AlreadyRunning : BookingRunOutcome
    data class Planned(val date: java.time.LocalDate, val plan: DayPlan) : BookingRunOutcome
    data class Disabled(val date: java.time.LocalDate) : BookingRunOutcome
    data class NoSeat(val date: java.time.LocalDate, val reason: NoSeatReason) : BookingRunOutcome
    data class NeedsHuman(val reason: String) : BookingRunOutcome
    /** 余座查询在重试窗口内仍未成功（没有产生任何提交）。 */
    data class QueryFailed(val date: java.time.LocalDate, val message: String) : BookingRunOutcome
}

/** 一轮签到 / 签退推进的结果（显式分类，不吞原因）。 */
sealed interface AttendanceRunOutcome {
    data class Idle(val reason: String) : AttendanceRunOutcome
    data class CheckedIn(val segment: ReservationSegment) : AttendanceRunOutcome
    data class CheckedOut(val segment: ReservationSegment) : AttendanceRunOutcome

    /** 服务端明确「还没到时间」或传输失败已确认未完成：调度把下一次动作排到 [retryAt]。 */
    data class RetryLater(val retryAt: java.time.LocalDateTime, val reason: String) : AttendanceRunOutcome

    /** 已提交但暂时无法在服务端确认到已签到 / 已签退状态，不会重复提交。 */
    data class Unverified(
        val kind: SeatAttendanceActionKind,
        val segment: ReservationSegment,
        val reason: String,
    ) : AttendanceRunOutcome

    /** 业务拒绝、会话过期或风控导致该动作失败（已记终态，不无限重试）。 */
    data class Failed(
        val kind: SeatAttendanceActionKind,
        val segment: ReservationSegment,
        val reason: String,
    ) : AttendanceRunOutcome

    /** 窗口已过期仍未完成，已标记错过并高优提醒（每种只提醒一次）。 */
    data class Missed(
        val kind: SeatAttendanceActionKind,
        val segment: ReservationSegment,
        val reason: String,
    ) : AttendanceRunOutcome

    data class NeedsHuman(val reason: String) : AttendanceRunOutcome
}

/** 超星会话在界面上的四态。 */
enum class SeatSessionState(val label: String) {
    NOT_LOGGED_IN("未登录"),
    CONNECTED("已登录"),
    EXPIRED("登录已过期"),
    CHECK_FAILED("暂时无法确认登录状态"),
}

/**
 * 由「Cookie 是否存在」与「实际只读请求结果」共同判定会话状态。
 *
 * 登录成功以实际能请求座位接口为准，不只看 Cookie 名字。
 */
internal object SeatSessionEvaluator {
    fun evaluate(hasCookie: Boolean, probe: SeatReadResult?): SeatSessionState = when {
        !hasCookie -> SeatSessionState.NOT_LOGGED_IN
        probe == null -> SeatSessionState.CHECK_FAILED
        probe is SeatReadResult.Success -> SeatSessionState.CONNECTED
        probe is SeatReadResult.SessionExpired -> SeatSessionState.EXPIRED
        else -> SeatSessionState.CHECK_FAILED
    }
}
