package edu.swun.aci.campus.bus

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 末班、跨零点、周末边界、三态与班次数来源。
 *
 * 每个期望值都直接来自用例里的「3 班 / 2 班」时刻表，不引用任何 30 / 12 常量。
 */
class BusBoardBoundariesTest {

    private val schedule = schedule(
        BusDayType.WEEKDAY to listOf("07:30", "08:00", "22:30"),
        BusDayType.WEEKEND_HOLIDAY to listOf("08:00", "22:00"),
    )

    @Test
    @DisplayName("末班后：next 为空，明日首班带日期与时刻")
    fun afterLastDepartureReturnsTomorrowFirst() {
        val monday = LocalDate.of(2026, 12, 7)
        val board = project(monday, LocalTime.of(23, 0))

        assertNull(board.next, "末班之后不能还挂着今天的下一班")
        val tomorrow = board.tomorrowFirst
        assertEquals(LocalDate.of(2026, 12, 8), tomorrow?.date)
        assertEquals(LocalTime.of(7, 30), tomorrow?.time)
        assertEquals(BusServiceState.ENDED, board.serviceState)
        assertEquals(3, board.totalCount, "班次数必须来自数据")
    }

    @Test
    @DisplayName("跨零点：00:10 的下一班是今天 07:30，不是明日")
    fun justAfterMidnightUsesTodayFirstBus() {
        val monday = LocalDate.of(2026, 12, 7)
        val board = project(monday, LocalTime.of(0, 10))

        assertEquals(LocalTime.of(7, 30), board.next?.time)
        assertEquals(440L, board.next?.minutesLeft, "00:10 → 07:30 是 7 小时 20 分")
        assertNull(board.tomorrowFirst)
    }

    @Test
    @DisplayName("周五末班后：明日按双休日班次，08:00")
    fun fridayNightUsesWeekendSchedule() {
        val friday = LocalDate.of(2026, 12, 11)
        val board = project(friday, LocalTime.of(23, 0))

        assertEquals(LocalDate.of(2026, 12, 12), board.tomorrowFirst?.date)
        assertEquals(LocalTime.of(8, 0), board.tomorrowFirst?.time)
    }

    @Test
    @DisplayName("周日末班后：明日按工作日班次，07:30")
    fun sundayNightUsesWeekdaySchedule() {
        val sunday = LocalDate.of(2026, 12, 13)
        val board = project(sunday, LocalTime.of(23, 0), BusDayType.WEEKEND_HOLIDAY)

        assertEquals(LocalDate.of(2026, 12, 14), board.tomorrowFirst?.date)
        assertEquals(LocalTime.of(7, 30), board.tomorrowFirst?.time)
    }

    @Test
    @DisplayName("节假日覆盖：被标记为节假日的周一按双休日班次")
    fun holidayDateOverridesWeekday() {
        val holiday = LocalDate.of(2026, 12, 7)
        val withHoliday = BusSchedule(
            days = schedule.days,
            holidayDates = setOf(holiday),
        )
        val board = BusBoardProjector.project(
            withHoliday,
            BusDirection.AIRPORT_TO_WUHOU,
            withHoliday.dayTypeFor(holiday),
            LocalDateTime.of(holiday, LocalTime.of(7, 0)),
        )

        assertEquals(BusDayType.WEEKEND_HOLIDAY, board.dayType)
        assertEquals(LocalTime.of(8, 0), board.next?.time)
    }

    @Test
    @DisplayName("带秒的 now：已经过了发车秒数的那一班不能再算下一班")
    fun secondsCannotSneakInAPastDeparture() {
        val monday = LocalDate.of(2026, 12, 7)
        val justAfter = BusBoardProjector.project(
            schedule,
            BusDirection.AIRPORT_TO_WUHOU,
            BusDayType.WEEKDAY,
            LocalDateTime.of(monday, LocalTime.of(7, 30, 30)),
        )
        assertEquals(LocalTime.of(8, 0), justAfter.next?.time)

        val justBefore = BusBoardProjector.project(
            schedule,
            BusDirection.AIRPORT_TO_WUHOU,
            BusDayType.WEEKDAY,
            LocalDateTime.of(monday, LocalTime.of(7, 29, 59)),
        )
        assertEquals(LocalTime.of(7, 30), justBefore.next?.time)
    }

    @Test
    @DisplayName("三态：>10 分钟通电待命，<=10 分钟即将发车，末班后收班")
    fun serviceStateBoundaries() {
        val monday = LocalDate.of(2026, 12, 7)
        assertEquals(BusServiceState.POWERED, project(monday, LocalTime.of(7, 19)).serviceState)
        assertEquals(BusServiceState.LIVE, project(monday, LocalTime.of(7, 20)).serviceState)
        assertEquals(BusServiceState.LIVE, project(monday, LocalTime.of(7, 30)).serviceState)
        assertEquals(BusServiceState.POWERED, project(monday, LocalTime.of(7, 31)).serviceState)
        assertEquals(BusServiceState.ENDED, project(monday, LocalTime.of(22, 31)).serviceState)
    }

    @Test
    @DisplayName("时刻表状态：早于 now 的全部已发，恰有一个下一班，其余未发")
    fun slotStates() {
        val monday = LocalDate.of(2026, 12, 7)
        val board = project(monday, LocalTime.of(8, 0))

        assertEquals(listOf(BusSlotState.DEPARTED, BusSlotState.NEXT, BusSlotState.UPCOMING), board.slots.map { it.state })
        assertEquals(1, board.nextIndex)
        assertEquals(LocalTime.of(22, 30), board.lastToday)
    }

    @Test
    @DisplayName("数据里只有 2 班时页面看到的也是 2 班，不写死 30 / 12")
    fun countsComeFromData() {
        val tiny = BusSchedule(
            days = listOf(
                BusDaySchedule(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, listOf(LocalTime.of(9, 0), LocalTime.of(9, 30))),
                BusDaySchedule(BusDirection.WUHOU_TO_AIRPORT, BusDayType.WEEKDAY, listOf(LocalTime.of(9, 10), LocalTime.of(9, 40), LocalTime.of(10, 10))),
            ),
        )
        val out = BusBoardProjector.project(tiny, BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, LocalDateTime.of(2026, 12, 7, 8, 0))
        val back = BusBoardProjector.project(tiny, BusDirection.WUHOU_TO_AIRPORT, BusDayType.WEEKDAY, LocalDateTime.of(2026, 12, 7, 8, 0))

        assertEquals(2, out.totalCount)
        assertEquals(3, back.totalCount)
        assertTrue(out.slots.none { it.time == LocalTime.of(10, 10) }, "另一个方向的班次不能串进来")
    }

    @Test
    @DisplayName("空表：board 是明确的空，不编造下一班")
    fun emptyScheduleStaysEmpty() {
        val empty = BusSchedule(days = emptyList())
        val board = BusBoardProjector.project(
            empty,
            BusDirection.AIRPORT_TO_WUHOU,
            BusDayType.WEEKDAY,
            LocalDateTime.of(2026, 12, 7, 9, 0),
        )

        assertTrue(board.slots.isEmpty())
        assertNull(board.next)
        assertNull(board.tomorrowFirst)
        assertEquals(BusServiceState.ENDED, board.serviceState)
        assertEquals(0, board.totalCount)
    }

    private fun project(date: LocalDate, time: LocalTime, dayType: BusDayType = BusDayType.WEEKDAY): BusBoard =
        BusBoardProjector.project(
            schedule,
            BusDirection.AIRPORT_TO_WUHOU,
            dayType,
            LocalDateTime.of(date, time),
        )
}
