package edu.swun.aci.campus.rooms

import java.time.LocalDate
import java.time.LocalTime

/** 校区。与原型三个校区一致；教务接口的校区编号属于来源适配器，不进这里。 */
enum class Campus(val label: String) {
    AIRPORT("航空港"),
    WUHOU("武侯"),
    TAIPINGYUAN("太平园"),
}

/**
 * 节次范围（闭区间），全天 1–12 节。
 *
 * 页面既能选单个节次，也能选两节联排或整个半天；越界直接拒绝，避免把 13 节
 * 悄悄截成 12 节。
 */
data class SlotRange(val first: Int, val last: Int) {

    init {
        require(first in MIN..MAX) { "节次必须落在 $MIN–$MAX，实际 first=$first" }
        require(last in MIN..MAX) { "节次必须落在 $MIN–$MAX，实际 last=$last" }
        require(first <= last) { "节次范围起点不能晚于终点：$first–$last" }
    }

    /** 覆盖的节数。 */
    val count: Int get() = last - first + 1

    companion object {
        const val MIN: Int = 1
        const val MAX: Int = 12

        /** 单个节次（「查看下一节」与精确查询用）。 */
        fun single(slot: Int): SlotRange = SlotRange(slot, slot)

        /** 六个两节联排：1–2 / 3–4 / 5–6 / 7–8 / 9–10 / 11–12。 */
        val pairs: List<SlotRange> = listOf(
            SlotRange(1, 2),
            SlotRange(3, 4),
            SlotRange(5, 6),
            SlotRange(7, 8),
            SlotRange(9, 10),
            SlotRange(11, 12),
        )

        /** 三个半天：上午 1–4 / 下午 5–8 / 晚上 9–12。 */
        val halfDays: List<SlotRange> = listOf(
            SlotRange(1, 4),
            SlotRange(5, 8),
            SlotRange(9, 12),
        )

        /**
         * 按传入时间推算默认联排节次（不读墙钟）。
         *
         * 分界取自民大作息与原型：10:00 / 14:00 / 16:00 / 19:00 / 21:00；
         * 上课前落到第 1–2 节，21:00 以后落到第 11–12 节。
         */
        fun currentPairAt(time: LocalTime): SlotRange {
            val minutes = time.hour * 60 + time.minute
            val boundaries = intArrayOf(10 * 60, 14 * 60, 16 * 60, 19 * 60, 21 * 60)
            var index = 0
            for ((i, boundary) in boundaries.withIndex()) {
                if (minutes >= boundary) index = i + 1
            }
            return pairs[index]
        }
    }
}

/** 来源给出的一条空闲教室记录。楼栋与教室是原始值，分组在 [EmptyRoomBoard.of] 里做一次。 */
data class EmptyRoomRecord(
    val buildingName: String,
    /** 楼栋的区注（A 区 / 东区 …）；来源没有就留空，页面不猜。 */
    val buildingArea: String = "",
    /** 教室号，例如 `201` / `B203` / `M-222`。 */
    val roomName: String,
)

/** 查询条件。日期与节次由页面给出；[forceRefresh] 为 true 时绕过缓存。 */
data class EmptyRoomQuery(
    val campus: Campus,
    val date: LocalDate,
    val slot: SlotRange,
    val forceRefresh: Boolean = false,
)

/** 按教学楼 → 楼层分组后的结果。空 [buildings] 表示「确实没有空闲教室」，不是「没数据」。 */
data class EmptyRoomBoard(
    val campus: Campus,
    val date: LocalDate,
    val slot: SlotRange,
    val buildings: List<EmptyRoomBuilding>,
) {

    fun matches(query: EmptyRoomQuery): Boolean = campus == query.campus && date == query.date && slot == query.slot

    val roomCount: Int get() = buildings.sumOf { it.roomCount }

    val isEmpty: Boolean get() = roomCount == 0

    companion object {
        /**
         * 一次完成分组、去重与排序：
         * - 楼栋按来源首次出现顺序（教务列表本身稳定），不按拼音猜；
         * - 楼层按数值升序，认不出楼层的排最后；
         * - 房间按自然序（201 < 210 < 1001），同楼同层重名只留一条。
         */
        fun of(
            campus: Campus,
            date: LocalDate,
            slot: SlotRange,
            records: List<EmptyRoomRecord>,
        ): EmptyRoomBoard {
            val grouped = LinkedHashMap<String, MutableList<EmptyRoomRecord>>()
            for (record in records) {
                grouped.getOrPut(record.buildingName) { mutableListOf() }.add(record)
            }
            val buildings = grouped.map { (name, rows) ->
                val area = rows.firstOrNull { it.buildingArea.isNotBlank() }?.buildingArea.orEmpty()
                val floors = LinkedHashMap<String, MutableSet<String>>()
                for (row in rows) {
                    val label = floorLabelOf(row.roomName)
                    floors.getOrPut(label) { LinkedHashSet() }.add(row.roomName)
                }
                val sortedFloors = floors.entries
                    .sortedWith(compareBy({ floorRank(it.key) }, { it.key }))
                    .map { (label, rooms) ->
                        EmptyRoomFloor(label, rooms.sortedWith(::naturalCompare))
                    }
                EmptyRoomBuilding(name, area, sortedFloors)
            }
            return EmptyRoomBoard(campus, date, slot, buildings)
        }
    }
}

/** 一栋教学楼：卡头信息 + 楼层行。 */
data class EmptyRoomBuilding(
    val name: String,
    val area: String,
    val floors: List<EmptyRoomFloor>,
) {
    val roomCount: Int get() = floors.sumOf { it.rooms.size }
}

/** 一个楼层行：`2F` 徽标 + 该层教室号。 */
data class EmptyRoomFloor(
    val label: String,
    val rooms: List<String>,
)

/**
 * 教室号 → 楼层徽标。
 *
 * 只认末尾三位数字（`B203` / `M-222` / `1203` 都是 2F）；认不出就归到 `?`，
 * 不猜成 1F——猜错会让整栋楼的楼层行失真。
 */
internal fun floorLabelOf(roomName: String): String {
    val match = Regex("""(\d{3})$""").find(roomName.trim()) ?: return "?"
    return match.groupValues[1].first() + "F"
}

/** 楼层排序权重：`?` 排最后，其余按数值。 */
private fun floorRank(label: String): Int =
    label.removeSuffix("F").toIntOrNull() ?: Int.MAX_VALUE

/**
 * 自然序比较：数字段按数值比，非数字段按字符串比。
 *
 * 直接用字符串序会把 `1001` 排在 `201` 前面，与教室号直觉不符。
 */
internal fun naturalCompare(a: String, b: String): Int {
    val left = tokenize(a)
    val right = tokenize(b)
    for (i in 0 until minOf(left.size, right.size)) {
        val x = left[i]
        val y = right[i]
        val bothNumeric = x.isNotEmpty() && y.isNotEmpty() && x.all { it.isDigit() } && y.all { it.isDigit() }
        val compared = if (bothNumeric) x.toLong().compareTo(y.toLong()) else x.compareTo(y)
        if (compared != 0) return compared
    }
    return left.size.compareTo(right.size)
}

private fun tokenize(value: String): List<String> =
    Regex("""\d+|\D+""").findAll(value).map { it.value }.toList()
