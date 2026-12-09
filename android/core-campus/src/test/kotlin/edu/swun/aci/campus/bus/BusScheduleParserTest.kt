package edu.swun.aci.campus.bus

import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 来源解析：接口班次类型 + 方向 + 时刻字符串 → 纯时刻表。 */
class BusScheduleParserTest {

    @Test
    @DisplayName("按方向 / 班次类型分组、去重并升序排列")
    fun groupsDeduplicatesAndSorts() {
        val result = BusScheduleParser.parse(
            listOf(
                BusSourceDeparture(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, "08:00"),
                BusSourceDeparture(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, "07:30"),
                BusSourceDeparture(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, "07:30"),
                BusSourceDeparture(BusDirection.WUHOU_TO_AIRPORT, BusDayType.WEEKDAY, "07:45"),
                BusSourceDeparture(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKEND_HOLIDAY, "08:00"),
            ),
        )

        val schedule = (result as BusScheduleParse.Ok).schedule
        assertEquals(
            listOf(LocalTime.of(7, 30), LocalTime.of(8, 0)),
            schedule.times(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY),
        )
        assertEquals(
            listOf(LocalTime.of(7, 45)),
            schedule.times(BusDirection.WUHOU_TO_AIRPORT, BusDayType.WEEKDAY),
        )
        assertEquals(
            listOf(LocalTime.of(8, 0)),
            schedule.times(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKEND_HOLIDAY),
        )
    }

    @Test
    @DisplayName("非法时刻是显式失败，不静默丢行")
    fun malformedTimeIsExplicitFailure() {
        val result = BusScheduleParser.parse(
            listOf(
                BusSourceDeparture(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, "07:30"),
                BusSourceDeparture(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, "7点半"),
            ),
        )

        assertTrue(result is BusScheduleParse.Malformed, "实际 $result")
        assertTrue((result as BusScheduleParse.Malformed).problems.single().contains("7点半"))
    }

    @Test
    @DisplayName("空行是合法的空表，不是解析失败")
    fun emptyRowsAreValidEmptySchedule() {
        val result = BusScheduleParser.parse(emptyList())
        val schedule = (result as BusScheduleParse.Ok).schedule
        assertTrue(schedule.times(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY).isEmpty())
    }

    @Test
    @DisplayName("节假日日期与车程原样带进时刻表")
    fun holidayAndTravelMinutesCarryThrough() {
        val holiday = LocalDate.of(2026, 12, 7)
        val result = BusScheduleParser.parse(
            rows = listOf(BusSourceDeparture(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, "07:30")),
            holidayDates = setOf(holiday),
            travelMinutes = mapOf(BusDayType.WEEKDAY to 25),
        )
        val schedule = (result as BusScheduleParse.Ok).schedule

        assertEquals(BusDayType.WEEKEND_HOLIDAY, schedule.dayTypeFor(holiday))
        assertEquals(25, schedule.travelMinutesFor(BusDayType.WEEKDAY))
    }
}
