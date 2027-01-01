package edu.swun.aci.campus.bus

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** 校车往返方向。站点名只在一处定义，页面不另写一份。 */
enum class BusDirection(
    val fromStation: String,
    val toStation: String,
    val fromShort: String,
    val toShort: String,
) {
    AIRPORT_TO_WUHOU("航空港校区", "武侯校区", "航空港", "武侯"),
    WUHOU_TO_AIRPORT("武侯校区", "航空港校区", "武侯", "航空港"),
    ;

    val reversed: BusDirection
        get() = when (this) {
            AIRPORT_TO_WUHOU -> WUHOU_TO_AIRPORT
            WUHOU_TO_AIRPORT -> AIRPORT_TO_WUHOU
        }
}

/**
 * 班次类型。真实类型由接口的 `busTypeList` 下发，这里只承载「工作日 / 双休日 · 节假日」
 * 两种语义；班次数永远从数据里数，不写死 30 或 12。
 */
enum class BusDayType(val label: String) {
    WEEKDAY("工作日（周一至周五）"),
    WEEKEND_HOLIDAY("双休日 · 节假日"),
    ;

    companion object {
        /** 按星期判断；法定节假日由 [BusSchedule.holidayDates] 覆盖。 */
        fun forDate(date: LocalDate): BusDayType =
            when (date.dayOfWeek) {
                DayOfWeek.SATURDAY, DayOfWeek.SUNDAY -> WEEKEND_HOLIDAY
                else -> WEEKDAY
            }
    }
}

/** 某方向、某班次类型的一整天时刻表。 */
data class BusDaySchedule(
    val direction: BusDirection,
    val dayType: BusDayType,
    val times: List<LocalTime>,
)

/**
 * 校车时刻表。它是「来源解析」之后的纯数据：接口班次类型、方向与时刻都收在这里，
 * board 推算与页面都不再认识任何接口字段。
 */
data class BusSchedule(
    val days: List<BusDaySchedule>,
    /** 法定节假日：命中这些日期的「今天 / 明天」都按双休日班次推算。 */
    val holidayDates: Set<LocalDate> = emptySet(),
    /** 每个班次类型的单程车程（分钟）；接口没给就不显示这一行。 */
    val travelMinutes: Map<BusDayType, Int> = emptyMap(),
) {
    fun times(direction: BusDirection, dayType: BusDayType): List<LocalTime> =
        days.asSequence()
            .filter { it.direction == direction && it.dayType == dayType }
            .flatMap { it.times.asSequence() }
            .distinct()
            .sorted()
            .toList()

    fun dayTypeFor(date: LocalDate): BusDayType =
        if (date in holidayDates) BusDayType.WEEKEND_HOLIDAY else BusDayType.forDate(date)

    fun travelMinutesFor(dayType: BusDayType): Int? = travelMinutes[dayType]
}

/** 一次 board 查询。`now` 由调用方传入，board 不读墙钟。 */
data class BusQuery(
    val direction: BusDirection,
    val dayType: BusDayType,
    val now: LocalDateTime,
)

/** 时刻表里一班的展示状态：已发 / 下一班 / 未发。 */
enum class BusSlotState {
    DEPARTED,
    NEXT,
    UPCOMING,
}

data class BusSlot(
    val time: LocalTime,
    val state: BusSlotState,
)

/** 发车台的三态：通电待命 / 即将发车 / 深夜收班。 */
enum class BusServiceState {
    POWERED,
    LIVE,
    ENDED,
}

data class BusNext(
    val time: LocalTime,
    val minutesLeft: Long,
)

/** 末班之后给出的明日首班；`date` 让页面能写明「明日 · 12月9日」。 */
data class BusTomorrowFirst(
    val date: LocalDate,
    val time: LocalTime,
    val minutesLeft: Long,
)

/**
 * 校车 board：页面只消费这个对象，不再自己算下一班、末班或剩余分钟。
 *
 * 不变式：
 *  - [next] 为空时，只要明日有班就一定有 [tomorrowFirst]；
 *  - [next] 永不早于项目传入的 `now`；
 *  - [totalCount] 是当日班次条数，来自数据，不是常量。
 */
data class BusBoard(
    val direction: BusDirection,
    val dayType: BusDayType,
    val now: LocalDateTime,
    val slots: List<BusSlot>,
    val next: BusNext?,
    val tomorrowFirst: BusTomorrowFirst?,
    val serviceState: BusServiceState,
    val lastToday: LocalTime?,
    val travelMinutes: Int?,
    /** 校车在往返轨道上的位置（0 = 起点，1 = 终点）。 */
    val trackProgress: Float,
) {
    fun matches(query: BusQuery): Boolean = direction == query.direction && dayType == query.dayType &&
        now.toLocalDate() == query.now.toLocalDate() && now.toLocalTime().withSecond(0).withNano(0) ==
        query.now.toLocalTime().withSecond(0).withNano(0)

    val totalCount: Int get() = slots.size

    val nextIndex: Int?
        get() = slots.indexOfFirst { it.state == BusSlotState.NEXT }.takeIf { it >= 0 }

    val hasServiceToday: Boolean get() = slots.isNotEmpty()
}

/** 纯推算：把一份时刻表投影成某一时刻的 board。 */
object BusBoardProjector {

    /** 「即将发车」的阈值：下一班在 10 分钟内。 */
    const val LIVE_WINDOW_MINUTES: Long = 10L

    fun project(
        schedule: BusSchedule,
        direction: BusDirection,
        dayType: BusDayType,
        now: LocalDateTime,
    ): BusBoard {
        val times = schedule.times(direction, dayType)
        val nowTime = now.toLocalTime()
        val nextIndex = times.indexOfFirst { !it.isBefore(nowTime) }

        val next = nextIndex.takeIf { it >= 0 }?.let { index ->
            BusNext(
                time = times[index],
                minutesLeft = minutesUntil(now, now.toLocalDate(), times[index]),
            )
        }

        val tomorrowFirst = if (next == null) {
            val tomorrow = now.toLocalDate().plusDays(1)
            val tomorrowType = schedule.dayTypeFor(tomorrow)
            schedule.times(direction, tomorrowType).firstOrNull()?.let { first ->
                BusTomorrowFirst(
                    date = tomorrow,
                    time = first,
                    minutesLeft = minutesUntil(now, tomorrow, first),
                )
            }
        } else {
            null
        }

        val serviceState = when {
            next == null -> BusServiceState.ENDED
            next.minutesLeft <= LIVE_WINDOW_MINUTES -> BusServiceState.LIVE
            else -> BusServiceState.POWERED
        }

        val slots = times.mapIndexed { index, time ->
            val state = when {
                nextIndex < 0 || index < nextIndex -> BusSlotState.DEPARTED
                index == nextIndex -> BusSlotState.NEXT
                else -> BusSlotState.UPCOMING
            }
            BusSlot(time, state)
        }

        return BusBoard(
            direction = direction,
            dayType = dayType,
            now = now,
            slots = slots,
            next = next,
            tomorrowFirst = tomorrowFirst,
            serviceState = serviceState,
            lastToday = times.lastOrNull(),
            travelMinutes = schedule.travelMinutesFor(dayType),
            trackProgress = trackProgress(now, times, next == null),
        )
    }

    private fun minutesUntil(now: LocalDateTime, date: LocalDate, time: LocalTime): Long =
        java.time.Duration.between(now, LocalDateTime.of(date, time)).toMinutes().coerceAtLeast(0L)

    private fun trackProgress(now: LocalDateTime, times: List<LocalTime>, ended: Boolean): Float {
        if (times.isEmpty()) return 0f
        if (ended) return 1f
        if (times.size == 1) return 0f
        val first = times.first().toMinuteOfDay()
        val last = times.last().toMinuteOfDay()
        if (last <= first) return 1f
        val current = now.hour * 60 + now.minute + now.second / 60f
        return ((current - first) / (last - first).toFloat()).coerceIn(0f, 1f)
    }

    private fun LocalTime.toMinuteOfDay(): Int = hour * 60 + minute
}
