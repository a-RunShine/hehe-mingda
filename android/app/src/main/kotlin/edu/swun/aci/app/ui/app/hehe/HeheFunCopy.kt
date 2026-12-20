package edu.swun.aci.app.ui.app.hehe

import java.time.DayOfWeek
import java.time.LocalDateTime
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
 * 民大校园作息与年级判断的纯规则。
 *
 * 只读本地学号、学期名与课表字段，不联网、不猜年级。
 */
object HeheCampusRule {

    private val TERM_START_YEAR = Regex("""(20\d{2})\s*[–—\-]\s*20\d{2}""")
    private val UNDERGRAD_ID = Regex("""^(20\d{2})\d{4,}$""")

    /**
     * 只有当学号为 8 位以上纯数字且前 4 位入学年份与当前学年起始年一致时，才认为是大一。
     * 空值、演示学号、研究生或非标准格式一律返回 false。
     */
    fun isLikelyFreshman(username: String, termName: String): Boolean {
        val trimmedId = username.trim()
        val idMatch = UNDERGRAD_ID.matchEntire(trimmedId) ?: return false
        val termMatch = TERM_START_YEAR.find(termName) ?: return false
        return idMatch.groupValues[1] == termMatch.groupValues[1]
    }

    /** 按节次 1 或开始时间 08:30 / 8:30 判定单节课是否为早八。 */
    fun isMorningEightThirty(startSection: Int, startTime: String): Boolean {
        val normalized = startTime.trim()
        return startSection == 1 || normalized.startsWith("08:30") || normalized.startsWith("8:30")
    }

    /** 从 (startSection, startTime) 列表判断当天是否有早八。 */
    fun hasMorningEightThirty(courses: Iterable<Pair<Int, String>>): Boolean =
        courses.any { (section, time) -> isMorningEightThirty(section, time) }

    /** 周日到周四 23:30 熄灯，周五周六 00:00 熄灯。 */
    fun isLateLightsOutDay(dayOfWeek: DayOfWeek): Boolean =
        dayOfWeek == DayOfWeek.FRIDAY || dayOfWeek == DayOfWeek.SATURDAY

    /** 周日到周四返回 23:30，周五周六返回 00:00。 */
    fun lightsOutLabel(dayOfWeek: DayOfWeek): String =
        if (isLateLightsOutDay(dayOfWeek)) "00:00" else "23:30"
}

/** 首页今日课表课程卡参与「探头小脸」挑选的纯输入。 */
data class TodayCoursePeekCandidate(
    val startSection: Int,
    val startTime: String,
    val isFinished: Boolean,
)

/** 首页今日课表特殊课程上沿的「探头小脸 + 一句话气泡」。 */
data class CoursePeekSpec(
    val courseIndex: Int,
    val expression: HeheExpression,
    val bubbleText: String,
)

/**
 * 民大时段小语录与早八 / 熄灯小字的纯文案表。
 *
 * 不含任何界面图标字符，不做官方应用或免拍照承诺；只读本地时间与课表，不联网。
 */
object HeheFunCopy {

    private val lines: Map<HeheTimeSlot, List<String>> = mapOf(
        HeheTimeSlot.EARLY_MORNING to listOf(
            "8:30 早八前先喘口气，民大早安。",
            "大一工作日 7:30 早自习，食堂豆浆油条还在等你。",
            "慢慢来，第一节 8:30 的课来得及。",
        ),
        HeheTimeSlot.MORNING to listOf(
            "上午的课撑一撑，下课冲 5 食堂热拌菜。",
            "课间记得抬头看看民大的天。",
            "笔记跟上节奏就行。",
        ),
        HeheTimeSlot.NOON to listOf(
            "午饭高峰，5 食堂热拌菜或鸭腿饭错峰更香。",
            "吃完饭走两步，别急着坐下。",
            "午休十分钟也是赚到。",
        ),
        HeheTimeSlot.AFTERNOON to listOf(
            "下午容易困，水杯别忘了。",
            "撑过这两节就去操场吹风。",
            "课表再满，也留口气。",
        ),
        HeheTimeSlot.EVENING to listOf(
            "晚饭来一份 5 食堂热拌菜，算是今天的奖励。",
            "晚风正好，慢慢走回宿舍。",
            "今晚的课结束就轻松了。",
        ),
        HeheTimeSlot.LATE_CHECKIN to listOf(
            "21:30 到了，记得看看晚打卡。",
            "晚打卡进度看一眼，心里有数。",
            "别熬太晚，打完卡等着熄灯歇。",
        ),
        HeheTimeSlot.LATE_NIGHT to listOf(
            "夜深了，明天 8:30 早八记得定闹钟。",
            "周日到周四 23:30 熄灯，周五周六 00:00 熄灯。",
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

    fun greetingFor(time: LocalTime, index: Int, dayOfWeek: DayOfWeek? = null): String {
        val slot = slotFor(time)
        val list = lines.getValue(slot)
        val picked = list[Math.floorMod(index, list.size)]
        if (slot == HeheTimeSlot.LATE_NIGHT && dayOfWeek != null && picked.contains("熄灯")) {
            return if (HeheCampusRule.isLateLightsOutDay(dayOfWeek)) {
                "今晚 00:00 熄灯，别熬过头。"
            } else {
                "今晚 23:30 熄灯，早点歇。"
            }
        }
        return picked
    }

    /**
     * 首页日期行下方的轻巧搞笑小字；非早间 / 睡前时段返回 null。
     */
    fun homeMorningQuip(
        now: LocalDateTime,
        hasEarlyClassToday: Boolean,
        hasEarlyClassTomorrow: Boolean,
        isFreshman: Boolean,
    ): String? {
        val minuteOfDay = now.hour * 60 + now.minute
        val today = now.dayOfWeek
        val tomorrow = today.plus(1)
        val isWeekdayToday = today !in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        val isWeekdayTomorrow = tomorrow !in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        val isLateLightsOut = HeheCampusRule.isLateLightsOutDay(today)

        // 06:00 - 07:29 且工作日且大一
        if (minuteOfDay in 360..449 && isWeekdayToday && isFreshman) {
            return "7:30 早自习要来喽，再赖五分钟真来不及了"
        }
        // 06:00 - 08:29 早间
        if (minuteOfDay in 360..509) {
            return if (hasEarlyClassToday) {
                "8:30 早八要来喽，豆浆油条拿着跑"
            } else {
                "今天不用赶早八，踏实多睡会儿"
            }
        }
        // 21:00 - 23:59 睡前
        if (minuteOfDay in 1260..1439) {
            if (isWeekdayTomorrow && isFreshman) {
                return if (isLateLightsOut) {
                    "明天 7:30 早自习要来喽，闹钟定三个起步"
                } else {
                    "明天 7:30 早自习要来喽，11 点半熄灯前把闹钟定三个起步"
                }
            }
            if (hasEarlyClassTomorrow) {
                return if (isLateLightsOut) {
                    "明天 8:30 早八要来喽，今晚十二点熄灯别熬过头"
                } else {
                    "明天 8:30 早八要来喽，十一点半熄灯前老实躺平"
                }
            }
            if (minuteOfDay in 1380..1439) {
                return if (isLateLightsOut) {
                    "今晚十二点才熄灯，多白嫖半小时"
                } else {
                    "十一点半马上熄灯了，手机充上电没"
                }
            }
        }
        return null
    }

    private fun pickRotating(options: List<String>, dayOfYear: Int): String =
        options[Math.floorMod(dayOfYear, options.size)]

    private fun isEveningClass(course: TodayCoursePeekCandidate): Boolean {
        val hour = course.startTime.trim().substringBefore(":").toIntOrNull() ?: 0
        return course.startSection >= 9 || hour >= 19
    }

    /**
     * 每天最多挑 1 节课程卡挂上「探头小脸 + 一句话气泡」，优先跟着当天进度走：
     * - 存在未上完的课时，只从未上完的课里按优先级挑选；
     * - 全部上完时，挂在最后一节课并切换到收尾文案。
     * 按 dayOfYear 做确定性轮换，不依赖随机数。
     */
    fun pickTodayCoursePeek(
        courses: List<TodayCoursePeekCandidate>,
        dayOfWeek: DayOfWeek,
        dayOfYear: Int,
    ): CoursePeekSpec? {
        if (courses.isEmpty()) return null

        val unfinished = courses.withIndex().filter { !it.value.isFinished }
        if (unfinished.isEmpty()) {
            val bubble = if (dayOfWeek == DayOfWeek.FRIDAY) {
                "这周课全上完了，放假喽"
            } else {
                pickRotating(
                    listOf("今天的课全上完了，去吃顿好的", "今天课上完喽，冲鸭腿饭奖励自己"),
                    dayOfYear,
                )
            }
            return CoursePeekSpec(
                courseIndex = courses.lastIndex,
                expression = HeheExpression.HAPPY_MOON,
                bubbleText = bubble,
            )
        }

        // 1. 8:30 早八
        unfinished.firstOrNull { (_, c) ->
            HeheCampusRule.isMorningEightThirty(c.startSection, c.startTime)
        }?.let { (idx, _) ->
            return CoursePeekSpec(idx, HeheExpression.RAISED_BROW, "8:30 早八要来喽，挺住")
        }

        // 2. 周五最后一节
        if (dayOfWeek == DayOfWeek.FRIDAY) {
            unfinished.firstOrNull { (idx, _) -> idx == courses.lastIndex }?.let { (idx, _) ->
                return CoursePeekSpec(idx, HeheExpression.HAPPY_MOON, "这周最后一节，上完放假喽")
            }
        }

        // 3. 午饭前 3–4 节
        unfinished.firstOrNull { (_, c) ->
            val t = c.startTime.trim()
            c.startSection == 3 || t.startsWith("10:20") || t.startsWith("10:25")
        }?.let { (idx, _) ->
            return CoursePeekSpec(
                idx,
                HeheExpression.PEEK_RIGHT,
                pickRotating(listOf("下课冲 5 食堂热拌菜", "下课食堂鸭腿饭走起"), dayOfYear),
            )
        }

        // 4. 晚饭 / 健身前 7–8 节
        unfinished.firstOrNull { (_, c) ->
            val t = c.startTime.trim()
            c.startSection == 7 || t.startsWith("15:55") || t.startsWith("16:00")
        }?.let { (idx, _) ->
            return CoursePeekSpec(
                idx,
                HeheExpression.PEEK_RIGHT,
                pickRotating(
                    listOf("下课练完冲鸭腿饭，蛋白质拉满", "晚饭 5 食堂热拌菜还是鸭腿饭"),
                    dayOfYear,
                ),
            )
        }

        // 5. 今天最后一节
        unfinished.firstOrNull { (idx, _) -> idx == courses.lastIndex }?.let { (idx, c) ->
            return if (isEveningClass(c)) {
                CoursePeekSpec(idx, HeheExpression.CHILL_SMIRK, "晚课撑完早点回寝室")
            } else {
                CoursePeekSpec(
                    idx,
                    HeheExpression.SMIRK,
                    pickRotating(
                        listOf("今天最后一节，上完去练完冲鸭腿饭", "撑完这节今天收工"),
                        dayOfYear,
                    ),
                )
            }
        }

        // 6. 下午两点犯困课（5–6 节）
        unfinished.firstOrNull { (_, c) ->
            val t = c.startTime.trim()
            c.startSection == 5 || t.startsWith("14:00")
        }?.let { (idx, _) ->
            return CoursePeekSpec(idx, HeheExpression.CHILL_SMIRK, "下午两点最容易困，顶住")
        }

        // 7. 满课日吐槽（挂在第一节未上完的课上）
        if (courses.size >= 4) {
            return CoursePeekSpec(
                unfinished.first().index,
                HeheExpression.RAISED_BROW,
                "今天满课，慢慢熬着吧",
            )
        }

        // 8. 其他晚课
        unfinished.firstOrNull { (_, c) -> isEveningClass(c) }?.let { (idx, _) ->
            return CoursePeekSpec(idx, HeheExpression.CHILL_SMIRK, "晚课撑完早点回寝室")
        }

        return null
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
