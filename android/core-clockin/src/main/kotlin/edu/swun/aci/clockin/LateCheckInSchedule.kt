package edu.swun.aci.clockin

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * 晚打卡调度规则的唯一来源（ADR-0018）。
 *
 * 21:30 只是固定唤醒 / 开始轮询的墙钟时刻，不是晚打卡时段本身：每天仍要查服务端当天
 * 下发的 [ClockInWindow]，拿不到截止时刻时才按 23:50 兜底。App 侧闹钟、前台服务
 * 唤醒锁、轮询会话与首页 / 详情文案都从这里取，不再各存一份字面量。
 *
 * 纯 JVM，不读墙钟、不依赖 Android。
 */
object LateCheckInSchedule {

    /** 每天固定的开始轮询时刻。 */
    val FIXED_START_TIME: LocalTime = LocalTime.of(21, 30)

    /** 查不到当天时段截止时刻时的兜底收工时刻。 */
    val FALLBACK_END_TIME: LocalTime = LocalTime.of(23, 50)

    /** 轮询节拍：每 1 分钟一轮。 */
    const val POLL_INTERVAL_MILLIS: Long = 60_000L

    private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** 固定开始时刻的文本形式，供界面文案使用。 */
    fun fixedStartText(): String = FIXED_START_TIME.format(HHMM)

    /** 今天 21:30 还没过就排今天，否则排明天。 */
    fun nextFixedStartAt(now: LocalDateTime): LocalDateTime {
        val today = LocalDateTime.of(now.toLocalDate(), FIXED_START_TIME)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    /** 是否落在 21:30～23:50 的轮询窗口内（含两端）。 */
    fun isInPollingWindow(time: LocalTime): Boolean =
        !time.isBefore(FIXED_START_TIME) && !time.isAfter(FALLBACK_END_TIME)

    /** 按当天时段（或 23:50 兜底）算出轮询 / 唤醒锁的截止时刻。 */
    fun resolveDeadline(window: ClockInWindow?, date: LocalDate): LocalDateTime =
        LocalDateTime.of(date, window?.end ?: FALLBACK_END_TIME)

    /** 只有已知截止时刻（例如缓存时段的结束）时算截止；缺失时 23:50 兜底。 */
    fun deadlineFor(date: LocalDate, cachedWindowEnd: LocalTime?): LocalDateTime =
        LocalDateTime.of(date, cachedWindowEnd ?: FALLBACK_END_TIME)

    /** 当前是否早于每天固定的开始轮询时刻。 */
    fun isBeforeFixedStart(time: LocalTime): Boolean = time.isBefore(FIXED_START_TIME)
}
