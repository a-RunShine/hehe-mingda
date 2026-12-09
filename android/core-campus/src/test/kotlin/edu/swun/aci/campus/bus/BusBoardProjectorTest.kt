package edu.swun.aci.campus.bus

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 校车 board 的纯推算。所有用例都传入 `now`，不读墙钟。
 *
 * 班次清单刻意用 3 班 / 2 班这种与真实时刻表无关的小数据：
 * 推算若写死 30 班或 12 班，这里会直接红。
 */
class BusBoardProjectorTest {

    @Test
    @DisplayName("下一班永不早于 now：全天逐分钟扫一遍，next 要么不早于 now，要么明确是明日首班")
    fun nextNeverEarlierThanNow() {
        val schedule = schedule(
            BusDayType.WEEKDAY to listOf("07:30", "08:00", "22:30"),
            BusDayType.WEEKEND_HOLIDAY to listOf("08:00", "22:00"),
        )
        val day = LocalDate.of(2026, 12, 7) // 周一
        for (minute in 0 until 24 * 60) {
            val now = LocalDateTime.of(day, LocalTime.MIDNIGHT).plusMinutes(minute.toLong())
            val board = BusBoardProjector.project(schedule, BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, now)
            val next = board.next
            if (next == null) {
                assertNotNull(board.tomorrowFirst, "now=$now 没有下一班时必须给明日首班")
            } else {
                assertFalse(
                    next.time.isBefore(now.toLocalTime()),
                    "now=$now 的下一班是 ${next.time}，早于 now",
                )
                assertTrue(next.minutesLeft >= 0, "now=$now 的剩余分钟为负：${next.minutesLeft}")
            }
        }
    }
}

/** 同一组时刻同时用于两个方向；班次条数刻意很小，写死 30/12 会红。 */
internal fun schedule(vararg days: Pair<BusDayType, List<String>>): BusSchedule =
    BusSchedule(
        days = days.flatMap { (dayType, times) ->
            val parsed = times.map { parseTime(it) }
            BusDirection.entries.map { BusDaySchedule(it, dayType, parsed) }
        },
    )

internal fun parseTime(text: String): LocalTime {
    val parts = text.split(":")
    return LocalTime.of(parts[0].toInt(), parts[1].toInt())
}

