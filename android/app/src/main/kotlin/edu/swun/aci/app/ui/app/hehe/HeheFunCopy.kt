package edu.swun.aci.app.ui.app.hehe

import java.time.LocalTime

/** 民大作息七时段，用于「我的」顶部时段小语录。 */
enum class HeheTimeSlot {
    EARLY_MORNING,
    MORNING,
    NOON,
    AFTERNOON,
    EVENING,
    LATE_CHECKIN,
    LATE_NIGHT,
}

/** 时段小语录当前指针：所在时段 + 该时段内用户翻到的句子索引。 */
data class HeheGreetingCursor(
    val slot: HeheTimeSlot,
    val index: Int,
)

/**
 * 民大时段小语录的纯文案表。
 *
 * 不含任何界面图标字符，不做官方应用或免拍照承诺；只读本地时间，不联网。
 */
object HeheFunCopy {

    private val lines: Map<HeheTimeSlot, List<String>> = mapOf(
        HeheTimeSlot.EARLY_MORNING to listOf(
            "早八前先喘口气，民大早安。",
            "食堂豆浆油条还在等你。",
            "慢慢来，第一节课来得及。",
        ),
        HeheTimeSlot.MORNING to listOf(
            "上午的课撑一撑，下课就去吃饭。",
            "课间记得抬头看看民大的天。",
            "笔记跟上节奏就行。",
        ),
        HeheTimeSlot.NOON to listOf(
            "午饭高峰，错峰更香。",
            "吃完饭走两步，别急着坐下。",
            "午休十分钟也是赚到。",
        ),
        HeheTimeSlot.AFTERNOON to listOf(
            "下午容易困，水杯别忘了。",
            "撑过这两节就去操场吹风。",
            "课表再满，也留口气。",
        ),
        HeheTimeSlot.EVENING to listOf(
            "晚饭吃点什么，算是今天的奖励。",
            "晚风正好，慢慢走回宿舍。",
            "今晚的课结束就轻松了。",
        ),
        HeheTimeSlot.LATE_CHECKIN to listOf(
            "21:30 到了，记得看看晚打卡。",
            "晚打卡进度看一眼，心里有数。",
            "别熬太晚，打完卡就歇。",
        ),
        HeheTimeSlot.LATE_NIGHT to listOf(
            "夜深了，明天早八记得定闹钟。",
            "宿舍灯熄了，早点睡。",
            "今天的事到这儿，明天再说。",
        ),
    )

    fun slotFor(time: LocalTime): HeheTimeSlot {
        val minuteOfDay = time.hour * 60 + time.minute
        return when (minuteOfDay) {
            in 360..509 -> HeheTimeSlot.EARLY_MORNING
            in 510..689 -> HeheTimeSlot.MORNING
            in 690..839 -> HeheTimeSlot.NOON
            in 840..1079 -> HeheTimeSlot.AFTERNOON
            in 1080..1259 -> HeheTimeSlot.EVENING
            in 1260..1349 -> HeheTimeSlot.LATE_CHECKIN
            else -> HeheTimeSlot.LATE_NIGHT
        }
    }

    fun linesFor(slot: HeheTimeSlot): List<String> = lines.getValue(slot)

    fun greetingFor(time: LocalTime, index: Int): String {
        val list = lines.getValue(slotFor(time))
        return list[Math.floorMod(index, list.size)]
    }

    fun nextGreetingIndex(time: LocalTime, currentIndex: Int): Int {
        val size = lines.getValue(slotFor(time)).size
        return (Math.floorMod(currentIndex, size) + 1) % size
    }

    /**
     * 重新对表后的语录指针：跨时段归零回第一句，同一时段保留用户手动「换一句」的索引。
     */
    fun greetingCursorFor(
        previousSlot: HeheTimeSlot,
        currentTime: LocalTime,
        currentIndex: Int,
    ): HeheGreetingCursor {
        val slot = slotFor(currentTime)
        return HeheGreetingCursor(
            slot = slot,
            index = if (slot == previousSlot) currentIndex else 0,
        )
    }
}
