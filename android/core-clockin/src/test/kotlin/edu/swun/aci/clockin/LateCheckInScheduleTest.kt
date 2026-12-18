package edu.swun.aci.clockin

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 晚打卡调度单一来源的纯 JVM 契约（ADR-0018）。 */
class LateCheckInScheduleTest {

    private val date: LocalDate = LocalDate.of(2026, 12, 8)

    @Test
    @DisplayName("21:30 固定唤醒、23:50 兜底只存一份")
    fun 常量单一来源() {
        assertEquals(LocalTime.of(21, 30), LateCheckInSchedule.FIXED_START_TIME)
        assertEquals(LocalTime.of(23, 50), LateCheckInSchedule.FALLBACK_END_TIME)
        assertEquals("21:30", LateCheckInSchedule.fixedStartText())
        assertEquals(60_000L, LateCheckInSchedule.POLL_INTERVAL_MILLIS)
    }

    @Test
    @DisplayName("下次固定唤醒：21:30 前排今天，正点与之后排明天")
    fun 下次固定唤醒() {
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(21, 30)),
            LateCheckInSchedule.nextFixedStartAt(LocalDateTime.of(date, LocalTime.of(20, 0))),
        )
        assertEquals(
            LocalDateTime.of(date.plusDays(1), LocalTime.of(21, 30)),
            LateCheckInSchedule.nextFixedStartAt(LocalDateTime.of(date, LocalTime.of(21, 30))),
        )
        assertEquals(
            LocalDateTime.of(date.plusDays(1), LocalTime.of(21, 30)),
            LateCheckInSchedule.nextFixedStartAt(LocalDateTime.of(date, LocalTime.of(23, 51))),
        )
    }

    @Test
    @DisplayName("轮询窗口为 21:30～23:50 闭区间")
    fun 轮询窗口() {
        assertFalse(LateCheckInSchedule.isInPollingWindow(LocalTime.of(21, 29)))
        assertTrue(LateCheckInSchedule.isInPollingWindow(LocalTime.of(21, 30)))
        assertTrue(LateCheckInSchedule.isInPollingWindow(LocalTime.of(23, 50)))
        assertFalse(LateCheckInSchedule.isInPollingWindow(LocalTime.of(23, 51)))
        assertTrue(LateCheckInSchedule.isBeforeFixedStart(LocalTime.of(21, 29)))
        assertFalse(LateCheckInSchedule.isBeforeFixedStart(LocalTime.of(21, 30)))
    }

    @Test
    @DisplayName("截止时刻：有时段用时段结束，缺时段按 23:50 兜底")
    fun 截止时刻() {
        val window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 25))
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(23, 25)),
            LateCheckInSchedule.resolveDeadline(window, date),
        )
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(23, 50)),
            LateCheckInSchedule.resolveDeadline(null, date),
        )
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(23, 50)),
            LateCheckInSchedule.deadlineFor(date, null),
        )
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(22, 40)),
            LateCheckInSchedule.deadlineFor(date, LocalTime.of(22, 40)),
        )
    }
}
