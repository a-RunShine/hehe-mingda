package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 图书馆座位的硬规则与时间计划（Issue #107 阶段 1）。
 *
 * 规则只在这里写一份：18:00 开放次日预约、同时最多 4 次、单次最多 6 小时、
 * 30 分钟粒度、20 分钟弹性窗口。App 侧界面、阶段 2 的预约编排与阶段 3 的签到
 * 都从这里取，不再各存一份字面量。
 *
 * 纯 JVM：所有时间判断都显式传入 [LocalDateTime] / [LocalDate]，不读系统时钟。
 */
object SeatRules {

    /** 每天开放次日预约的墙钟时刻。 */
    val OPEN_TIME: LocalTime = LocalTime.of(18, 0)

    /** 学校所在时区：超星接口返回的毫秒时间戳按这个时区换算成当天分钟区间。 */
    val SHANGHAI_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 同一天同时有效的预约段上限。 */
    const val MAX_SIMULTANEOUS_RESERVATIONS: Int = 4

    /** 单次预约最长时长（分钟）：6 小时。 */
    const val MAX_RESERVATION_MINUTES: Int = 6 * 60

    /** 预约时间粒度（分钟）。 */
    const val SLOT_MINUTES: Int = 30

    /** 签到 / 签退弹性窗口（分钟）：按学校规则 20 分钟，方向以实测为准。 */
    const val FLEX_WINDOW_MINUTES: Int = 20

    /** 窗口内「还没到时间」或核验未通过时，下一次重试的最小间隔（秒）；窗口结束为上限。 */
    const val ATTENDANCE_RETRY_INTERVAL_SECONDS: Long = 60L

    /** 18:00 后余座数据尚未就绪时，秒级重试查询的窗口长度（秒）：默认到 18:03。 */
    const val BOOKING_RETRY_WINDOW_SECONDS: Int = 180

    /** 重试查询的间隔（毫秒），只在 18:00–18:03 窗口内使用。 */
    const val QUERY_RETRY_INTERVAL_MILLIS: Long = 1_000L

    const val MINUTES_PER_DAY: Int = 24 * 60

    /** 默认开放区间（原型 / 现有选座页可选的半小时格）：08:00–22:30；响应有开放区间时以响应为准。 */
    const val DEFAULT_OPEN_MINUTE: Int = 8 * 60
    const val DEFAULT_CLOSE_MINUTE: Int = 22 * 60 + 30

    /** 首期唯一支持的阅览室：南馆 2F-B，区域编号 12611。 */
    const val FIRST_ROOM_ID: Int = 12611
    const val FIRST_ROOM_NAME: String = "南馆 2F-B"

    /** 座位号范围：001–540，保留前导零。 */
    const val SEAT_NUMBER_MIN: Int = 1
    const val SEAT_NUMBER_MAX: Int = 540
    const val SEAT_NUMBER_DIGITS: Int = 3

    private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** 分钟数是否是 30 分钟粒度的对齐点。 */
    fun isSlotAligned(minute: Int): Boolean = minute % SLOT_MINUTES == 0

    /** 一天内的 30 分钟格数量。 */
    const val SLOT_COUNT: Int = MINUTES_PER_DAY / SLOT_MINUTES

    /** 某个分钟数所在的 30 分钟格下标（0..47）。 */
    fun slotOf(minute: Int): Int = minute / SLOT_MINUTES

    /** 某个 30 分钟格开始的分钟数。 */
    fun slotStartMinute(slot: Int): Int = slot * SLOT_MINUTES

    /** 把 0..1440 的分钟数格式化为 `HH:mm`（1440 显示为 `24:00`）。 */
    fun formatMinute(minute: Int): String = when {
        minute == MINUTES_PER_DAY -> "24:00"
        minute in 0 until MINUTES_PER_DAY -> {
            val h = minute / 60
            val m = minute % 60
            (if (h < 10) "0" else "") + h + ":" + (if (m < 10) "0" else "") + m
        }
        else -> minute.toString()
    }

    /** 解析 `HH:mm`（或 `H:mm` / `24:00`）；非法返回 null。 */
    fun parseMinute(text: String): Int? {
        val trimmed = text.trim()
        val match = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(trimmed) ?: return null
        val h = match.groupValues[1].toIntOrNull() ?: return null
        val m = match.groupValues[2].toIntOrNull() ?: return null
        if (m !in 0..59) return null
        if (h == 24 && m == 0) return MINUTES_PER_DAY
        if (h !in 0..23) return null
        return h * 60 + m
    }

    /**
     * 下一次开放预约的时刻：今天 18:00 还没到就是今天 18:00，否则明天 18:00。
     * 只回答「什么时候开抢」，不回答「抢哪一天」。
     */
    fun nextOpeningAt(now: LocalDateTime): LocalDateTime {
        val todayOpening = LocalDateTime.of(now.toLocalDate(), OPEN_TIME)
        // 正好 18:00:00 视为「正在开放」：目标日仍是次日；过了一秒才指向明天的开放。
        return if (!now.isAfter(todayOpening)) todayOpening else todayOpening.plusDays(1)
    }

    /** 某次 18:00 开放对应的目标日：开放日的次日。 */
    fun bookingDateForOpening(openingDate: LocalDate): LocalDate = openingDate.plusDays(1)

    /** 某天 18:00 开放的墙钟时刻。 */
    fun openingAt(runDate: LocalDate): LocalDateTime = LocalDateTime.of(runDate, OPEN_TIME)

    /** 18:00 后查询重试窗口的截止时刻（默认 18:03:00）。 */
    fun bookingRetryDeadline(runDate: LocalDate): LocalDateTime =
        openingAt(runDate).plusSeconds(BOOKING_RETRY_WINDOW_SECONDS.toLong())

    /** 当前是否落在 18:00–18:03 的查询重试窗口内（含 18:00，不含截止时刻）。 */
    fun isWithinBookingRetryWindow(now: LocalDateTime): Boolean {
        val opening = openingAt(now.toLocalDate())
        return !now.isBefore(opening) && now.isBefore(bookingRetryDeadline(now.toLocalDate()))
    }

    /** 下一次开放所对应的预约目标日。 */
    fun nextOpeningTargetDate(now: LocalDateTime): LocalDate =
        bookingDateForOpening(nextOpeningAt(now).toLocalDate())

    /**
     * 某天 18:00 执行时预约的目标日 = 执行日的次日。
     * 阶段 2 的调度器用它算「今晚抢哪天」。
     */
    fun targetDateForRun(runDate: LocalDate): LocalDate = runDate.plusDays(1)

    /** 当前是否已过今天的 18:00（含 18:00 整）。 */
    fun isOpeningTimeReached(now: LocalDateTime): Boolean =
        !now.toLocalTime().isBefore(OPEN_TIME)

    /**
     * 下一次开放时间的平实中文说明，例如：
     * 「今天 18:00 开放明天（12-29）的预约」/「明天 18:00 开放 12-30 的预约」。
     */
    fun nextOpeningHint(now: LocalDateTime): String {
        val opening = nextOpeningAt(now)
        val target = bookingDateForOpening(opening.toLocalDate())
        val openingDay = if (opening.toLocalDate() == now.toLocalDate()) "今天" else "明天"
        val targetLabel = "%02d-%02d".format(target.monthValue, target.dayOfMonth)
        val targetDayWord = when {
            target == now.toLocalDate() -> "今天"
            target == now.toLocalDate().plusDays(1) -> "明天"
            else -> targetLabel
        }
        return "$openingDay ${formatMinute(OPEN_TIME.hour * 60 + OPEN_TIME.minute)} 开放" +
            if (targetDayWord == targetLabel) " $targetLabel 的预约" else "$targetDayWord（$targetLabel）的预约"
    }
}
