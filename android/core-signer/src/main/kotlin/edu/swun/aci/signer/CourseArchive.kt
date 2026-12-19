package edu.swun.aci.signer

import java.time.LocalDate

/**
 * 课程抽屉里的纯判定：今日这一节的签到进度、周次文案。
 *
 * 为什么放在 `:core-signer`：这两件事都是「输入课表 + 今天 + 已签记录，输出一段可展示的结论」，
 * 没有任何 Android 依赖。放在 Composable 里就只能靠肉眼看，放在这里能逐条钉住
 * （尤其是进度状态这种会把「不知道」装成「没签」的边界）。
 */
object CourseArchivePlanner {

    /** 一条已签记录在判定里需要的两个事实：哪门课、哪一天。身份字段一概不参与。 */
    data class SignedOccurrence(val courseName: String, val date: LocalDate)

    /** 今日这一节此刻走到哪一步（原型 `#lessonSheet` 的 prog 档五种徽标）。 */
    enum class TodayProgressState { SIGNED, BLOCKED, MISSED, LIVE, WAITING }

    /** 时间轴上的一行。 */
    data class ProgressStep(val time: String, val title: String, val desc: String)

    /**
     * 周次文案：优先用教务 `zcmc`（可带 `(单)`/`(双)`），解析不出再退回 `skzc` 位图。
     * 两条都解析不出来就写「周次待定」—— 宁可说不知道，不编一个「1-16 周」。
     */
    fun weekText(course: CourseScheduleItem): String {
        val zcmc = course.zcmc?.trim().orEmpty()
        if (zcmc.isNotEmpty()) {
            formatZcmc(zcmc)?.let { return it }
        }
        val weeks = weeksOfBitmap(course.skzc)
        if (weeks.isEmpty()) return "周次待定"
        if (weeks.size == 1) return weeks.first().toString() + " 周"
        val step1 = weeks.zipWithNext { a, b -> b - a }.all { it == 1 }
        if (step1) return weeks.first().toString() + "-" + weeks.last() + " 周"
        val step2 = weeks.zipWithNext { a, b -> b - a }.all { it == 2 }
        if (step2) {
            return weeks.first().toString() + "-" + weeks.last() +
                " 周（" + (if (weeks.first() % 2 == 1) "单" else "双") + "）"
        }
        return weeks.joinToString("、")
    }

    private val SEPARATORS = Regex("[,，、;；]")
    private val RANGE = Regex("""第?(\d+)(?:-(\d+))?""")

    internal fun formatZcmc(zcmc: String): String? {
        val parity = when {
            zcmc.contains('单') -> "单"
            zcmc.contains('双') -> "双"
            else -> null
        }
        val ranges = ArrayList<Pair<Int, Int>>()
        for (part in SEPARATORS.split(zcmc)) {
            val text = part.trim()
            if (text.isEmpty()) continue
            val match = RANGE.find(text) ?: continue
            val start = match.groupValues[1].toIntOrNull() ?: continue
            val end = match.groupValues[2].toIntOrNull() ?: start
            if (start <= 0 || end < start) continue
            ranges.add(start to end)
        }
        if (ranges.isEmpty()) return null
        val body = ranges.joinToString("、") { (a, b) -> if (a == b) a.toString() else a.toString() + "-" + b }
        return body + " 周" + (parity?.let { "（" + it + "）" } ?: "")
    }

    internal fun weeksOfBitmap(bitmap: String?): List<Int> {
        val raw = bitmap?.trim().orEmpty()
        if (!WeekResolver.isBitmap(raw)) return emptyList()
        return raw.withIndex().filter { it.value == '1' }.map { it.index + 1 }
    }

    /**
     * 今日这一节的进度状态。
     *
     * 顺序是有讲究的：已签 > 教室没坐标 > 已过下课 > 正在守候 > 待签。
     * 「教室没坐标」必须排在「已过点」前面 —— 那是有坐标就能签上的事，先告诉用户去点地图，
     * 而不是先判一句「没签上」。
     */
    fun progressState(
        signed: Boolean,
        roomConfirmed: Boolean,
        nowMinutes: Int,
        startMinutes: Int,
        endMinutes: Int,
        guardOn: Boolean,
        openMinutes: Int = startMinutes - 15,
    ): TodayProgressState = when {
        signed -> TodayProgressState.SIGNED
        !roomConfirmed -> TodayProgressState.BLOCKED
        nowMinutes > endMinutes -> TodayProgressState.MISSED
        guardOn && nowMinutes >= openMinutes -> TodayProgressState.LIVE
        else -> TodayProgressState.WAITING
    }

    /** 进度抽屉的时间轴文案；[pollSeconds] 是当前轮询间隔，界面上不写死「8 秒」。 */
    fun progressTimeline(
        state: TodayProgressState,
        startMinutes: Int,
        endMinutes: Int,
        pollSeconds: Int,
        roomText: String,
        guardOn: Boolean,
        bindingNote: String = "",
    ): List<ProgressStep> {
        val open = (startMinutes - 15).coerceAtLeast(0)
        val poll = pollSeconds.toString() + " 秒"
        val watch = if (guardOn) {
            "签到时间一到就盯着，每 " + poll + " 看一眼老师发没发。"
        } else {
            "自动值守关着，这一节不排定时、也不会替你签。"
        }
        return when (state) {
            TodayProgressState.SIGNED -> listOf(
                ProgressStep(InsightEngine.fmtClock(open), "签到时间到", watch),
                ProgressStep(InsightEngine.fmtClock(startMinutes), "老师发起了签到", "自动发现就提交，不等你动手。"),
                ProgressStep(InsightEngine.fmtClock(startMinutes + 1), "已经替你提交了", "出勤状态正常，这一节不用你管了。"),
            )
            TodayProgressState.LIVE -> listOf(
                ProgressStep(InsightEngine.fmtClock(open), "签到时间到", "已经在试，每 " + poll + " 一轮。"),
                ProgressStep("现在", "老师还没发起", "还在试，" + InsightEngine.fmtClock(endMinutes) + " 关窗。"),
            )
            TodayProgressState.BLOCKED -> listOf(
                ProgressStep(
                    InsightEngine.fmtClock((startMinutes - 10).coerceAtLeast(0)),
                    "这个地点还没有绑定",
                    "签到时教务系统要坐标，" + roomText + " 还没有绑定，所以签不了。",
                ),
                ProgressStep("现在", "等你在地图上点一下", blockedBindLine(bindingNote)),
            )
            TodayProgressState.MISSED -> listOf(
                ProgressStep(InsightEngine.fmtClock(open), "签到时间到", watch),
                ProgressStep(InsightEngine.fmtClock(endMinutes), "关窗", "这一节本机没有签到记录。"),
            )
            TodayProgressState.WAITING -> listOf(
                ProgressStep(InsightEngine.fmtClock(open), "签到时间到", watch),
                ProgressStep(InsightEngine.fmtClock(startMinutes), "上课", "老师发起点到的话，我自己签，不用你动手。"),
                ProgressStep(
                    InsightEngine.fmtClock(endMinutes),
                    "关窗",
                    roomText + " 已经定位过，这间教室没有别的障碍。",
                ),
            )
        }
    }

    /**
     * 未匹配地点点一次会记住的范围。
     * 「整栋前缀 TY」覆盖同前缀以后的课；「仅原名 体育馆」只记住这一个原名。
     */
    private fun blockedBindLine(bindingNote: String): String {
        val note = bindingNote.trim()
        if (note.startsWith("仅原名 ")) {
            val name = note.removePrefix("仅原名 ").trim()
            return "点一次，以后只记住「" + name + "」这个原名。"
        }
        if (note.startsWith("整栋前缀 ")) {
            return "点一次，" + note + " 的课以后都能签。"
        }
        return "点一次，把这个地点绑上以后才能签。"
    }

    /** 进度徽标文案。 */
    fun stateLabel(state: TodayProgressState): String = when (state) {
        TodayProgressState.SIGNED -> "已签"
        TodayProgressState.LIVE -> "正在签"
        TodayProgressState.BLOCKED -> "签不了"
        TodayProgressState.MISSED -> "未签"
        TodayProgressState.WAITING -> "待签"
    }
}

/**
 * 周网格的课块分组：**整学期**的课表项都上格子，只有落在当前查看周次里的才是实的。
 *
 * 为什么要「全画 + 淡化」而不是「只画本周」：用户切到第 5 周时，如果第 13 周的课直接从
 * 格子里消失，他会以为这门课被删了。淡化让他知道「这门课存在，但这周不上」
 * （已归档于 `prototype-0.1.0` 的原型 README「非本周项降透明」；v3.34.1 的 `renderGrid` 目前按
 * `hitWeek` 过滤，没有画出这条，属于 #127 要求补上的差异）。
 */
object ScheduleGridPlanner {

    /** 一个课块；[active] 表示这一条在当前查看的周次里真的上课。 */
    data class GridBlock(
        val item: CourseScheduleItem,
        val startSection: Int,
        val endSection: Int,
        val active: Boolean,
    )

    /**
     * 节次解析不出来、星期越界或起止倒置的课表项不上格子（不猜位置）。
     *
     * 淡化块只用来回答「这门课存在，但这周不上」，所以**它不能压在实的块上**：
     * 同一格里如果既有本周的课、又有别的周的课，只画本周那一条 —— 否则两周的课叠在
     * 同一个格子里，用户看到的是一团糊，而不是「这周上什么」。
     * 实的块之间若互相重叠（脏数据），全部保留，让用户看得见冲突。
     */
    fun blocks(schedule: SemesterSchedule?, week: Int, days: Int = 7): List<GridBlock> {
        return plan(schedule, days).blocks(week)
    }

    /**
     * 整学期课表的一次性布置计划：解析节次与教学周只做一遍，之后每页按周取
     * 已算好的结果；同一周的结果是同一个列表实例，页重组时不再重复扫描整学期。
     */
    fun plan(schedule: SemesterSchedule?, days: Int = 7): ScheduleGridPlan =
        ScheduleGridPlan.build(schedule, days)
}

/**
 * 周网格的整学期布置计划：每一门课的位置与授课周只解析一次。
 *
 * 按查看周取 [blocks] 时只做一次「本周占格 + 淡化占格」的归属判断并缓存，
 * 周网格页翻周或重组时不再重扫整学期、也不再重跑周次解析。
 */
class ScheduleGridPlan internal constructor(
    private val placed: List<Placed>,
) {
    internal data class Placed(
        val item: CourseScheduleItem,
        val startSection: Int,
        val endSection: Int,
        val weeks: Set<Int>,
    )

    private val cache = java.util.concurrent.ConcurrentHashMap<Int, List<ScheduleGridPlanner.GridBlock>>()

    /** 某一查看周要画的课块（本周实课 + 不压住实课的非本周淡化块）。 */
    fun blocks(week: Int): List<ScheduleGridPlanner.GridBlock> =
        cache.getOrPut(week) { compute(week) }

    private fun compute(week: Int): List<ScheduleGridPlanner.GridBlock> {
        if (placed.isEmpty()) return emptyList()
        val all = placed.map {
            ScheduleGridPlanner.GridBlock(it.item, it.startSection, it.endSection, week in it.weeks)
        }
        // 先让实的块占位，再放淡化块；同一 (day, 节次) 被占过的淡化块直接不画。
        val occupied = HashSet<String>()
        val kept = ArrayList<ScheduleGridPlanner.GridBlock>()
        for (block in all.filter { it.active }) {
            for (section in block.startSection..block.endSection) occupied.add(block.item.skxq.toString() + ":" + section)
            kept.add(block)
        }
        for (block in all.filter { !it.active }) {
            val cells = (block.startSection..block.endSection).map { block.item.skxq.toString() + ":" + it }
            if (cells.any { it in occupied }) continue
            occupied.addAll(cells)
            kept.add(block)
        }
        return kept.sortedWith(compareBy({ it.item.skxq }, { it.startSection }, { it.item.kcm }))
    }

    companion object {
        internal fun build(schedule: SemesterSchedule?, days: Int): ScheduleGridPlan {
            if (schedule == null) return ScheduleGridPlan(emptyList())
            val placed = ArrayList<Placed>()
            for (item in schedule.items()) {
                val day = item.skxq
                if (day !in 1..days) continue
                val start = InsightEngine.sectionOf(item.ksjc) ?: continue
                val end = InsightEngine.sectionOf(item.jsjc) ?: continue
                if (start !in 1..InsightEngine.MAX_SECTION || end !in 1..InsightEngine.MAX_SECTION) continue
                if (end < start) continue
                placed.add(Placed(item, start, end, WeekResolver.resolve(item).weeks))
            }
            return ScheduleGridPlan(placed)
        }
    }
}
