package edu.swun.aci.campus.bus

import java.time.LocalDate
import java.time.LocalTime

/**
 * 接口侧的一行班次：方向、班次类型与 `HH:mm` 时刻。
 *
 * 真实网关的 JSON 字段由 `:app` 的适配器映射到这一行；本模块只认这三个语义，
 * 不把接口字段名带进 board 与页面。
 */
data class BusSourceDeparture(
    val direction: BusDirection,
    val dayType: BusDayType,
    val time: String,
)

sealed class BusScheduleParse {
    data class Ok(val schedule: BusSchedule) : BusScheduleParse()

    /** 只要有任意一行时刻解析不了就整体失败，不静默丢行。 */
    data class Malformed(val problems: List<String>) : BusScheduleParse()
}

object BusScheduleParser {

    fun parse(
        rows: List<BusSourceDeparture>,
        holidayDates: Set<LocalDate> = emptySet(),
        travelMinutes: Map<BusDayType, Int> = emptyMap(),
    ): BusScheduleParse {
        val problems = mutableListOf<String>()
        val parsed = rows.mapNotNull { row ->
            val time = parseTime(row.time)
            if (time == null) {
                problems += "班次时刻无法解析：${row.time}"
                null
            } else {
                row to time
            }
        }
        if (problems.isNotEmpty()) return BusScheduleParse.Malformed(problems)

        val days = parsed
            .groupBy { (row, _) -> row.direction to row.dayType }
            .map { (key, entries) ->
                BusDaySchedule(
                    direction = key.first,
                    dayType = key.second,
                    times = entries.map { it.second }.distinct().sorted(),
                )
            }

        return BusScheduleParse.Ok(
            BusSchedule(
                days = days,
                holidayDates = holidayDates,
                travelMinutes = travelMinutes,
            ),
        )
    }

    private val pattern = Regex("""^(\d{1,2}):(\d{2})$""")

    private fun parseTime(text: String): LocalTime? {
        val match = pattern.matchEntire(text.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }
}
