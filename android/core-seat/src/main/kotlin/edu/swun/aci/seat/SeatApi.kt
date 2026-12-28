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
) {
    /** 这条记录是否足以与某个预约段比对（座位号与起止时间都必须可解析）。 */
    val isUsableForMatch: Boolean
        get() = seat != null && startMinute != null && endMinute != null && startMinute < endMinute

    fun matches(segment: ReservationSegment): Boolean {
        if (!isUsableForMatch) return false
        if (date != null && date != segment.date) return false
        val recordSeat = SeatNumbers.normalizeOrNull(seat.orEmpty()) ?: seat.orEmpty().trim()
        if (recordSeat != segment.seat) return false
        val start = startMinute ?: return false
        val end = endMinute ?: return false
        // 时间有重叠即视为同一预约（服务端可能把连续段合并成一条展示）。
        return start < segment.endMinute && end > segment.startMinute
    }
}

/** 「我的预约」查询结果：与会话 / 传输 / 业务失败显式分类。 */
sealed interface SeatReservationsResult {
    data class Success(
        val date: LocalDate,
        val reservations: List<SeatReservationRecord>,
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

    /** 查询某日「我的预约」列表；真实契约见 [ChaoxingSeatEndpoints.reserveListUrl]。 */
    suspend fun myReservations(date: LocalDate): SeatReservationsResult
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
 * 阶段 2 由核心模块的 [ChaoxingSeatWriteAdapter] 实现预约提交与取消，并复用同一套
 * [SeatReadPort] 做核验；签到 / 签退保留到阶段 3，当前显式返回未实现且不发请求。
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

    /** 推进签到 / 签退状态到当前时刻；阶段 3 实现。 */
    suspend fun advanceAttendance(now: java.time.LocalDateTime): AttendanceRunOutcome
}

/** 一轮自动预约的结果。 */
sealed interface BookingRunOutcome {
    data class Planned(val date: java.time.LocalDate, val plan: DayPlan) : BookingRunOutcome
    data class Disabled(val date: java.time.LocalDate) : BookingRunOutcome
    data class NoSeat(val date: java.time.LocalDate, val reason: NoSeatReason) : BookingRunOutcome
    data class NeedsHuman(val reason: String) : BookingRunOutcome
    /** 余座查询在重试窗口内仍未成功（没有产生任何提交）。 */
    data class QueryFailed(val date: java.time.LocalDate, val message: String) : BookingRunOutcome
}

/** 一轮签到 / 签退推进的结果（阶段 3 填充；阶段 1 仅定义形状）。 */
sealed interface AttendanceRunOutcome {
    data class Idle(val reason: String) : AttendanceRunOutcome
    data class CheckedIn(val segment: ReservationSegment) : AttendanceRunOutcome
    data class CheckedOut(val segment: ReservationSegment) : AttendanceRunOutcome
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
