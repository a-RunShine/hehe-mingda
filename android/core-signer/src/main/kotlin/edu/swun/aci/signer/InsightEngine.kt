package edu.swun.aci.signer

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 课表洞察指标：把 `prototype-0.1.0` 标签里的原型「课表洞察」页（insight.html，v1.15.7）的公式
 * 逐条搬成纯 Kotlin。
 *
 * 为什么在 :core-signer：这些是**可判定的规则**（早八口径、连堂合并、午休扣除、
 * 分级阈值），必须与界面解耦后钉在 JVM 单测里；界面只负责把结果画出来。
 *
 * 口径来源与逐条对拍记录见 InsightEngineTest：每个函数上方注释保留 v1.15.7 的原式
 * （含行号），改公式时两边一起改，单测就是这条契约的机器判据。
 */
object InsightEngine {

    /** 原型 TERM_WEEKS（insight.html L428）：全学期周数默认 20。 */
    const val TERM_WEEKS: Int = 20

    /** 民大每节课的起止时刻（索引 = 节次，0 号占位）。 */
    private val PERIOD: List<Pair<String, String>?> = listOf(
        null,
        "08:30" to "09:15", "09:20" to "10:05", "10:25" to "11:10", "11:15" to "12:00",
        "14:00" to "14:45", "14:50" to "15:35", "15:55" to "16:40", "16:45" to "17:30",
        "19:00" to "19:45", "19:50" to "20:35", "20:40" to "21:25",
    )

    val DAY_CN: List<String> = listOf("一", "二", "三", "四", "五", "六", "日")

    /** 每天的最大节次（原型课表 1–11 节）。网格与档案统计都用这一个数。 */
    const val MAX_SECTION: Int = 11

    fun toMin(hhmm: String): Int {
        val parts = hhmm.split(":")
        return (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    /** 节次 -> 开始分钟；越界节次返回 null（脏数据不参与统计，不静默当 0）。 */
    fun periodStart(section: Int): Int? = PERIOD.getOrNull(section)?.let { toMin(it.first) }

    fun periodEnd(section: Int): Int? = PERIOD.getOrNull(section)?.let { toMin(it.second) }

    /** 原型 fmtClock（L464）：两位小时 + 两位分钟。 */
    fun fmtClock(minutes: Int): String =
        "%02d:%02d".format(Math.floorDiv(minutes, 60), Math.floorMod(minutes, 60))

    /**
     * 原型 fmtDur（L465）：0 →「0 分钟」，<60 →「N 分钟」，
     * 其余「H 小时 M 分」（数字与单位之间有一个空格，与原型逐字一致）。
     */
    fun fmtDur(minutes: Int): String = when {
        minutes <= 0 -> "0 分钟"
        minutes < 60 -> "${minutes} 分钟"
        minutes % 60 == 0 -> "${minutes / 60} 小时"
        else -> "${minutes / 60} 小时 ${minutes % 60} 分"
    }

    /** 把一节次区间（"01"/"1" 都可能出现）解析成 Int。 */
    fun sectionOf(raw: String): Int? = raw.trim().toIntOrNull()

    /** 一周里真正上课的条目（zcmc 优先，skzc 位图兜底，与 WeekResolver 同口径）。 */
    fun weekCourses(schedule: SemesterSchedule, week: Int): List<CourseScheduleItem> =
        schedule.items().filter { WeekResolver.resolve(it).weeks.contains(week) }

    // ------------------------------------------------------------ 学期进度 / 学费

    data class SemesterProgress(
        val totalLessons: Int,
        val finishedLessons: Int,
        val percent: Int,
        val fullDayEquivalent: Int,
        val remainingWeeks: Int,
        /** 原型 remainBeforeExam：本周（含）之后各周节数和。 */
        val remainBeforeExam: Int,
    )

    /** 每条排课的节数（原型 lessons = c.p1 - c.p0 + 1）。 */
    fun lessonsOf(course: CourseScheduleItem): Int {
        val s = sectionOf(course.ksjc) ?: return 0
        val e = sectionOf(course.jsjc) ?: return 0
        return if (e >= s) e - s + 1 else 0
    }

    /** 这门课在 totalWeeks 周内的实际上课周（原型 weeksCount 只数 1..TERM_WEEKS）。 */
    private fun weeksWithin(course: CourseScheduleItem, totalWeeks: Int): Set<Int> =
        WeekResolver.resolve(course).weeks.filter { it in 1..totalWeeks }.toSet()

    /**
     * 原型 semesterProgress（L545–557）：
     * total = 每周节数和；done = 第 1..cw 周节数和（**含本周尚未上的课**），
     * cw = min(max(week,1),TERM_WEEKS)；percent = floor((done*100+total/2)/total)；
     * daysEq = floor(done/8+0.5)；weeksToExam = max(TERM_WEEKS-cw,0)。
     */
    fun semesterProgress(
        schedule: SemesterSchedule,
        week: Int,
        totalWeeks: Int = TERM_WEEKS,
    ): SemesterProgress {
        val term = max(totalWeeks, 1)
        val weekly = IntArray(term + 1)
        for (course in schedule.items()) {
            val per = lessonsOf(course)
            if (per == 0) continue
            for (w in weeksWithin(course, term)) weekly[w] += per
        }
        val total = (1..term).sumOf { weekly[it] }
        val cw = week.coerceIn(1, term)
        val done = (1..cw).sumOf { weekly[it] }
        val percent = if (total == 0) 0 else ((done.toLong() * 100 + total / 2) / total).toInt()
        return SemesterProgress(
            totalLessons = total,
            finishedLessons = done,
            percent = percent.coerceIn(0, 100),
            fullDayEquivalent = floor(done / 8.0 + 0.5).toInt(),
            remainingWeeks = max(term - cw, 0),
            remainBeforeExam = (cw + 1..term).sumOf { weekly[it] },
        )
    }

    data class Tuition(
        /** 原型 per = tuition / p.total。 */
        val perLesson: Double,
        /** 原型 consumed = Math.floor(per * p.done)。 */
        val burned: Int,
        /** 本周每天**节数**（原型 daily 数组，长度 7）。 */
        val dailyLessons: List<Int>,
        val todayLessons: Int,
        /** 原型 todayValue = todayLessons * per，显示时四舍五入到元。 */
        val todayValue: Int,
        val annualFee: Int,
        val totalLessons: Int,
    ) {
        /** 某天的学费价值（原型行内 value.toFixed(0)）。 */
        fun valueOf(lessons: Int): Int = (lessons * perLesson).roundToInt()
    }

    /**
     * 原型 cardTuition（L871–912）：
     * per = TUITION ÷ p.total；daily[c.d-1] += lessons(c)；条宽 = 当天节数 ÷ 本周最多节数。
     */
    fun tuition(
        schedule: SemesterSchedule,
        week: Int,
        annualFee: Int,
        days: Int,
        todayIndex: Int,
        totalWeeks: Int = TERM_WEEKS,
    ): Tuition {
        val progress = semesterProgress(schedule, week, totalWeeks)
        val per = if (progress.totalLessons == 0) 0.0 else annualFee.toDouble() / progress.totalLessons
        val wc = weekCourses(schedule, week)
        val daily = (1..7).map { d -> wc.filter { it.skxq == d }.sumOf { lessonsOf(it) } }
        val todayLessons = daily.getOrElse(todayIndex - 1) { 0 }
        return Tuition(
            perLesson = per,
            burned = floor(per * progress.finishedLessons).toInt(),
            dailyLessons = daily,
            todayLessons = todayLessons,
            todayValue = (todayLessons * per).roundToInt(),
            annualFee = annualFee,
            totalLessons = progress.totalLessons,
        )
    }

    // ------------------------------------------------------------ 时段画像

    data class PeriodPortrait(
        val morning: Int,
        val afternoon: Int,
        val evening: Int,
        /** 原型 early++ 数的是**课块数**（第 1 节开课），不是节数。 */
        val earlyBlocks: Int,
        /** 原型 late++ 数的是**课块数**（≥18:00 开课）。 */
        val lateBlocks: Int,
        val earlyPercent: Int,
        val earlyLevel: String,
        val latePercent: Int,
        val lateLevel: String,
        val maxConsec: Int,
        val consecCount: Int,
        val gapCount: Int,
        val gapMinutes: Int,
    )

    /**
     * 原型 computeBundle（L483–543）的时段段：
     *
     * - 时段按**开始时间**：<12:00 上午、12:00–17:59 下午、≥18:00 晚间（slotOf）。
     * - 早八固定按第 1 节（v1.15.7 的 EARLY_MODE='clock'，08:30 上课即算早八）。
     * - early/late 数**块**，pct 四舍五入（floor((p*100+total/2)/total)）。
     * - 档位：早八 ≥40 重度 / ≥20 中度 / 其余轻度；
     *   熬夜 ≥25 昼夜颠倒型 / ≥10 资深夜猫型 / >0 偶尔熬夜型 / 0 从不熬夜。
     * - **不受「统计天数」影响**：原型 computeBundle(week) 没有 days 参数，
     *   只有健康卡与空闲卡按 days 过滤。
     */
    fun periodPortrait(schedule: SemesterSchedule, week: Int): PeriodPortrait? {
        val wc = weekCourses(schedule, week)
        if (wc.isEmpty()) return null
        var morning = 0
        var afternoon = 0
        var evening = 0
        var early = 0
        var late = 0
        for (c in wc) {
            val s = sectionOf(c.ksjc) ?: continue
            val e = sectionOf(c.jsjc) ?: continue
            val n = max(e - s + 1, 0)
            val start = periodStart(s) ?: continue
            when {
                start < 720 -> morning += n
                start < 1080 -> afternoon += n
                else -> evening += n
            }
            if (s == 1) early++
            if (start >= 1080) late++
        }
        val total = morning + afternoon + evening
        val earlyPercent = if (total == 0) 0 else ((early.toLong() * 100 + total / 2) / total).toInt()
        val latePercent = if (total == 0) 0 else ((late.toLong() * 100 + total / 2) / total).toInt()

        // 最长连堂：同日同课程，下一段起点晚于上一段终点就截断（原型 c.p0 > ce）。
        // 相邻的 1–2 与 3–4 是两段长度为 2，不并成 4。坐牢卡才跨课把紧挨着的节次并成一段。
        var maxConsec = 0
        var consecCount = 0
        for (d in 1..7) {
            val byCourse = wc.filter { it.skxq == d }.groupBy { it.kcm }
            for ((_, list) in byCourse) {
                val sorted = list.mapNotNull {
                    val s = sectionOf(it.ksjc) ?: return@mapNotNull null
                    val e = sectionOf(it.jsjc) ?: return@mapNotNull null
                    s to e
                }.sortedBy { it.first }
                var cs = -1
                var ce = -1
                val segs = ArrayList<Pair<Int, Int>>()
                for ((s, e) in sorted) {
                    if (cs < 0) {
                        cs = s
                        ce = e
                    } else if (ce > 0 && s > ce) {
                        segs.add(cs to ce)
                        cs = s
                        ce = e
                    } else {
                        ce = max(ce, e)
                    }
                }
                if (cs >= 0) segs.add(cs to ce)
                for ((s, e) in segs) {
                    val n = e - s + 1
                    if (n >= 2) {
                        consecCount++
                        if (n > maxConsec) maxConsec = n
                    }
                }
            }
        }

        // 尴尬空档：两课之间恰好隔 1 节（原型 L512–524）。
        //
        // gapMinutes 累计的是**那一节空档自身的长度**（pE(pe+1) - pS(pe+1)），
        // 不是两课之间的墙钟空档：正常课间休息（10/15/20 分钟）不计入。
        var gapCount = 0
        var gapMinutes = 0
        for (d in 1..7) {
            val sorted = wc.filter { it.skxq == d }.mapNotNull {
                val s = sectionOf(it.ksjc) ?: return@mapNotNull null
                val e = sectionOf(it.jsjc) ?: return@mapNotNull null
                s to e
            }.sortedBy { it.first }
            for (i in 1 until sorted.size) {
                val (_, pe) = sorted[i - 1]
                val (ns, _) = sorted[i]
                if (ns == pe + 2) {
                    gapCount++
                    val emptyStart = periodStart(pe + 1)
                    val emptyEnd = periodEnd(pe + 1)
                    if (emptyStart != null && emptyEnd != null) {
                        gapMinutes += max(emptyEnd - emptyStart, 0)
                    }
                }
            }
        }

        return PeriodPortrait(
            morning = morning,
            afternoon = afternoon,
            evening = evening,
            earlyBlocks = early,
            lateBlocks = late,
            earlyPercent = earlyPercent,
            earlyLevel = when {
                earlyPercent >= 40 -> "重度受害者"
                earlyPercent >= 20 -> "中度受害者"
                else -> "轻度受害者"
            },
            latePercent = latePercent,
            lateLevel = when {
                latePercent >= 25 -> "昼夜颠倒型"
                latePercent >= 10 -> "资深夜猫型"
                latePercent > 0 -> "偶尔熬夜型"
                else -> "从不熬夜"
            },
            maxConsec = maxConsec,
            consecCount = consecCount,
            gapCount = gapCount,
            gapMinutes = gapMinutes,
        )
    }

    // ------------------------------------------------------------ 作息健康

    data class Health(
        val score: Int,
        val level: String,
        val missRate: Int,
        val earlyDays: Int,
        val days: Int,
        val breakfastTag: String,
        val latest: Int,
        /** 最晚下课落在周几（0-based）；本周参与统计的天里无课时为 null。 */
        val latestDay: Int?,
        val earliest: Int,
        val nightRisk: String,
        val nightRiskLevel: Int,
        val breath: Int,
        val totalHalf: Int,
        val advice: String,
    )

    /**
     * 原型 healthIndex（L616–659）。
     *
     * - 早八：c.d <= days && c.p0 === 1 的**天数**（EARLY_MODE='clock'）。
     * - missRate = floor((earlyDays*100 + days/2) / days)。
     * - 早餐 35 / 熬夜 35 / 喘息 30；喘息 = 上午（<12:00 开始）或下午（12:00–17:59 开始）
     *   完全无课的半天数，项分 = min(breath*60/totalHalf, 30)。
     * - 熬夜看**最晚下课时刻**：<20:00 低、20:00–20:59 中、≥21:00 高。
     */
    fun healthIndex(schedule: SemesterSchedule, week: Int, days: Int): Health? {
        val wc = weekCourses(schedule, week)
        if (wc.isEmpty()) return null
        val totalHalf = days * 2
        val earlyDays = wc.filter { it.skxq in 1..days && sectionOf(it.ksjc) == 1 }
            .map { it.skxq }.toSet().size
        val missRate = ((earlyDays.toLong() * 100 + days / 2) / days).toInt()
        val breakfastTag = when {
            missRate <= 20 -> "早餐达人"
            missRate <= 50 -> "偶尔赶时间"
            else -> "早餐绝缘体"
        }

        var latest = -1
        var latestDay: Int? = null
        var earliest = Int.MAX_VALUE
        for (c in wc) {
            if (c.skxq > days) continue
            val e = sectionOf(c.jsjc)?.let { periodEnd(it) } ?: continue
            val s = sectionOf(c.ksjc)?.let { periodStart(it) } ?: continue
            if (e > latest) {
                latest = e
                latestDay = c.skxq - 1
            }
            if (s < earliest) earliest = s
        }
        if (earliest == Int.MAX_VALUE) earliest = -1
        val nightRiskLevel = if (latest < 1200) 0 else if (latest < 1260) 1 else 2
        val nightRisk = listOf("低风险", "中风险", "高风险")[nightRiskLevel]

        var breath = 0
        for (d in 1..days) {
            val dc = wc.filter { it.skxq == d }
            if (dc.none { (sectionOf(it.ksjc)?.let { s -> periodStart(s) } ?: 0) < 720 }) breath++
            if (dc.none {
                val s = sectionOf(it.ksjc)?.let { v -> periodStart(v) } ?: 0
                s in 720 until 1080
            }) breath++
        }

        val breakfastScore = when {
            missRate <= 20 -> 35.0
            missRate <= 50 -> 35.0 - (missRate - 20) * 17.0 / 30.0
            else -> max(18.0 - min(missRate - 50, 50) * 18.0 / 50.0, 0.0)
        }
        val nightScore = when (nightRiskLevel) {
            0 -> 35.0
            1 -> 26.0
            else -> max(18.0 - min(max(latest - 1260, 0), 120) * 10.0 / 120.0, 6.0)
        }
        val breathScore = min(breath * 60.0 / totalHalf, 30.0)
        val score = floor(breakfastScore + nightScore + breathScore).toInt().coerceIn(0, 100)
        val level = when {
            score >= 82 -> "作息标兵"
            score >= 66 -> "还算养生"
            score >= 50 -> "勉强活着"
            score >= 34 -> "亚健康预警"
            else -> "修仙预备役"
        }
        val bN = breakfastScore / 35.0
        val nN = nightScore / 35.0
        val rN = breathScore / 30.0
        val weakest = if (bN <= nN && bN <= rN) "早餐" else if (nN <= rN) "晚课收得太晚" else "几乎没有喘息的半天"
        val advice = when {
            nightRiskLevel == 2 && missRate > 50 ->
                "又早起又晚归，身体不是这么造的。晚上那节课下课后别再刷手机，明早那顿饭真别省。"
            nightRiskLevel == 2 ->
                "最晚要熬到 ${fmtClock(latest)} 才下课，回寝室早点躺下，把觉补回来比什么都强。"
            missRate > 50 ->
                "一周 ${earlyDays} 天早八（最早 ${fmtClock(earliest)}），前一晚把早餐备好，边走边啃也比空着强。"
            breath <= days / 2 ->
                "半天几乎排满，一周只有 ${breath} 个半天能喘气。找个小半天出去透口气，别把自己焊在教室里。"
            score >= 82 ->
                "堪称养生范本：早饭吃得上、${fmtClock(latest)} 就能收工、还有 ${breath} 个半天自由支配。"
            else -> "整体还行，主要短板是「${weakest}」，稍微挪一挪就更舒服了。"
        }
        return Health(
            score = score, level = level, missRate = missRate, earlyDays = earlyDays,
            days = days, breakfastTag = breakfastTag, latest = latest, latestDay = latestDay,
            earliest = earliest, nightRisk = nightRisk, nightRiskLevel = nightRiskLevel,
            breath = breath, totalHalf = totalHalf, advice = advice,
        )
    }

    // ------------------------------------------------------------ 坐牢指数

    data class Prison(
        val score: Int,
        val level: String,
        val chain4: Int,
        val maxMin: Int,
        val maxPeriods: Int,
        val maxDay: Int?,
        val amDays: Int,
        val pmDays: Int,
        val fullDays: Int,
        val flags: List<Int>,
        val roast: String,
    )

    /** 原型 prisonIndex（L661–725）：连堂 40% + 时长 35% + 天数 25%，时长扣午休。 */
    fun prisonIndex(schedule: SemesterSchedule, week: Int, days: Int): Prison? {
        val wc = weekCourses(schedule, week)
        if (wc.isEmpty()) return null
        val amEnds = PERIOD.filterNotNull().filter { toMin(it.first) < 720 }.map { toMin(it.second) }
        val pmStarts = PERIOD.filterNotNull().filter { toMin(it.first) >= 720 && toMin(it.first) < 1080 }
            .map { toMin(it.first) }
        val lunchStart = amEnds.maxOrNull() ?: 720
        val lunchEnd = pmStarts.minOrNull() ?: 840
        val hasLunch = lunchEnd - lunchStart >= 30

        var chain4 = 0
        var maxMin = 0
        var maxPeriods = 0
        var maxDay: Int? = null
        var amDays = 0
        var pmDays = 0
        var fullDays = 0
        val flags = ArrayList<Int>()

        for (d in 1..days) {
            val list = wc.filter { it.skxq == d }.mapNotNull {
                val s = sectionOf(it.ksjc) ?: return@mapNotNull null
                val e = sectionOf(it.jsjc) ?: return@mapNotNull null
                s to e
            }.sortedBy { it.first }
            if (list.isEmpty()) {
                flags.add(0)
                continue
            }
            // 同日跨课程相邻合并。
            val segs = ArrayList<Pair<Int, Int>>()
            var cs = list[0].first
            var ce = list[0].second
            for (i in 1 until list.size) {
                val (s, e) = list[i]
                if (s <= ce + 1) ce = max(ce, e) else {
                    segs.add(cs to ce)
                    cs = s
                    ce = e
                }
            }
            segs.add(cs to ce)

            var dayMax = 0
            var dayMaxP = 0
            for ((s, e) in segs) {
                val n = e - s + 1
                if (n >= 4) chain4++
                var dur = max((periodEnd(e) ?: 0) - (periodStart(s) ?: 0), 0)
                if (hasLunch) {
                    val ov = min(periodEnd(e) ?: 0, lunchEnd) - max(periodStart(s) ?: 0, lunchStart)
                    if (ov > 0) dur -= ov
                }
                if (dur > dayMax) {
                    dayMax = dur
                    dayMaxP = n
                }
            }
            if (dayMax > maxMin) {
                maxMin = dayMax
                maxPeriods = dayMaxP
                maxDay = d - 1
            }

            fun longestRun(from: Int, to: Int): Int {
                var best = 0
                for ((s, e) in segs) {
                    var run = 0
                    for (p in s..e) {
                        val st = periodStart(p) ?: 0
                        if (st >= from && st < to) {
                            run++
                            if (run > best) best = run
                        } else run = 0
                    }
                }
                return best
            }

            val amLock = longestRun(0, 720) >= 4
            val pmLock = longestRun(720, 1080) >= 4
            if (amLock) amDays++
            if (pmLock) pmDays++
            if (amLock && pmLock) fullDays++
            flags.add(if (amLock && pmLock) 4 else if (amLock) 2 else if (pmLock) 3 else 1)
        }

        val chainScore = min(chain4 * 100.0 / 6.0, 100.0)
        val durScore = ((maxMin - 90) / 150.0 * 100.0).coerceIn(0.0, 100.0)
        val dayScore = min((amDays + pmDays) * 100.0 / 6.0, 100.0)
        val score = floor(chainScore * 0.40 + durScore * 0.35 + dayScore * 0.25).toInt().coerceIn(0, 100)
        val level = when {
            score >= 85 -> "终身监禁"
            score >= 70 -> "重刑犯"
            score >= 52 -> "有期徒刑"
            score >= 32 -> "取保候审"
            score >= 15 -> "缓刑观察"
            else -> "自由人"
        }
        val dayText = maxDay?.let { "周" + DAY_CN.getOrElse(it) { "" } } ?: "本周"
        val roast = when {
            score >= 85 -> "这已经不是上课，是服刑。${dayText}连着 ${maxPeriods} 节不让走，建议直接在教室搭个铺。"
            score >= 70 -> "${dayText}一天坐穿 ${maxPeriods} 节（${fmtDur(maxMin)}），铁窗泪提前流干了。"
            fullDays > 0 -> "有 ${fullDays} 天被上午下午两头封死，记得提前囤好干粮和水，放风时间另算。"
            score >= 52 -> "上午下午轮着坐，一周 ${chain4} 段连堂，屁股和椅子之间已经产生感情了。"
            amDays > 0 && pmDays == 0 -> "${amDays} 天上午直接焊死在座位上，好在下午还能放放风。"
            pmDays > 0 && amDays == 0 -> "${pmDays} 天下午连轴转，上午倒是可以睡个懒觉，血赚。"
            score >= 15 -> "一周就 ${chain4} 段连堂，这叫劳逸结合，谈不上坐牢。"
            else -> "几乎没有连堂，你自由得像风，教室的门根本关不住你。"
        }
        return Prison(
            score = score, level = level, chain4 = chain4, maxMin = maxMin,
            maxPeriods = maxPeriods, maxDay = maxDay, amDays = amDays, pmDays = pmDays,
            fullDays = fullDays, flags = flags, roast = roast,
        )
    }

    // ------------------------------------------------------------ 空闲块

    data class FreeBlock(val day: Int, val start: Int, val end: Int, val cat: Int, val tag: String?, val minutes: Int)

    data class FreeBlocks(
        val totalMinutes: Int,
        /** 原型 avg = Math.floor(total/days)。 */
        val averageMinutes: Int,
        val longCount: Int,
        val longMinutes: Int,
        val shortCount: Int,
        val shortMinutes: Int,
        val fragCount: Int,
        val fragMinutes: Int,
        val bestDay: Int?,
        val bestMinutes: Int,
        val fragments: Int,
        val blocks: List<FreeBlock>,
    )

    /**
     * 原型 freeBlocks（L727–763）：窗口 08:30–21:25，逐日扣掉课程占用取补集；
     * ≤30 分钟碎片（cat 0）/ 31–120 短空闲（cat 1）/ >120 大段（cat 2）。
     */
    fun freeBlocks(schedule: SemesterSchedule, week: Int, days: Int): FreeBlocks {
        val wc = weekCourses(schedule, week)
        val windowStart = PERIOD.drop(1).filterNotNull().minOf { toMin(it.first) }
        val windowEnd = PERIOD.drop(1).filterNotNull().maxOf { toMin(it.second) }

        fun mk(d: Int, s: Int, e: Int): FreeBlock {
            val m = e - s
            val cat = if (m > 120) 2 else if (m > 30) 1 else 0
            val tag = when {
                s < 840 && e > 720 -> "适合午休"
                cat == 2 && e <= 720 -> "适合自习"
                cat == 2 && s >= 720 -> "适合外出"
                else -> null
            }
            return FreeBlock(d, s, e, cat, tag, m)
        }

        val blocks = ArrayList<FreeBlock>()
        for (d in 1..days) {
            val intervals = wc.filter { it.skxq == d }.mapNotNull {
                val s = sectionOf(it.ksjc)?.let { v -> periodStart(v) } ?: return@mapNotNull null
                val e = sectionOf(it.jsjc)?.let { v -> periodEnd(v) } ?: return@mapNotNull null
                max(s, windowStart) to min(e, windowEnd)
            }.filter { it.second > it.first }.sortedBy { it.first }
            val merged = ArrayList<Pair<Int, Int>>()
            for ((s, e) in intervals) {
                val last = merged.lastOrNull()
                if (last != null && s <= last.second) {
                    merged[merged.lastIndex] = last.first to max(last.second, e)
                } else merged.add(s to e)
            }
            var cur = windowStart
            for ((s, e) in merged) {
                if (s > cur) blocks.add(mk(d, cur, s))
                cur = max(cur, e)
            }
            if (cur < windowEnd) blocks.add(mk(d, cur, windowEnd))
        }
        val long = blocks.filter { it.cat == 2 }
        val short = blocks.filter { it.cat == 1 }
        val frag = blocks.filter { it.cat == 0 }
        val byDay = long.groupBy { it.day }.mapValues { (_, v) -> v.sumOf { it.minutes } }
        val best = byDay.maxByOrNull { it.value }
        val total = blocks.sumOf { it.minutes }
        return FreeBlocks(
            totalMinutes = total,
            averageMinutes = if (days <= 0) 0 else total / days,
            longCount = long.size,
            longMinutes = long.sumOf { it.minutes },
            shortCount = short.size,
            shortMinutes = short.sumOf { it.minutes },
            fragCount = frag.size,
            fragMinutes = frag.sumOf { it.minutes },
            bestDay = best?.key,
            bestMinutes = best?.value ?: 0,
            fragments = frag.size,
            blocks = blocks,
        )
    }

    /**
     * 原型 computeBundle 的 breakMin（L522）：
     * 同日相邻两课之间的实际休息累计（pS(next.p0) - pE(cur.p1)，只累加正值）。
     */
    fun weekBreakMinutes(schedule: SemesterSchedule, week: Int): Int {
        val wc = weekCourses(schedule, week)
        var total = 0
        for (d in 1..7) {
            val spans = wc.filter { it.skxq == d }.mapNotNull { c ->
                val s = sectionOf(c.ksjc)?.let { periodStart(it) } ?: return@mapNotNull null
                val e = sectionOf(c.jsjc)?.let { periodEnd(it) } ?: return@mapNotNull null
                s to e
            }.sortedBy { it.first }
            for (i in 1 until spans.size) {
                val m = spans[i].first - spans[i - 1].second
                if (m > 0) total += m
            }
        }
        return total
    }


    /** 原型 `daily`（computeBundle L526–527）：一周每天节数，长度 7。 */
    fun dailyLessonCounts(schedule: SemesterSchedule, week: Int): List<Int> {
        val wc = weekCourses(schedule, week)
        return (1..7).map { d -> wc.filter { it.skxq == d }.sumOf { lessonsOf(it) } }
    }

    /** 原型 `odd`/`even`（computeBundle L532–536）：全学期奇/偶周节数和。 */
    fun oddEvenLessons(schedule: SemesterSchedule, totalWeeks: Int = TERM_WEEKS): Pair<Int, Int> {
        val term = max(totalWeeks, 1)
        var odd = 0
        var even = 0
        for (course in schedule.items()) {
            val per = lessonsOf(course)
            if (per == 0) continue
            for (w in weeksWithin(course, term)) {
                if (w % 2 == 1) odd += per else even += per
            }
        }
        return odd to even
    }

    /** 原型 freeBlocks 的窗口：`min(开始)` – `max(结束)`（08:30–21:25）。 */
    fun freeWindow(): Pair<Int, Int> {
        val starts = PERIOD.drop(1).filterNotNull().map { toMin(it.first) }
        val ends = PERIOD.drop(1).filterNotNull().map { toMin(it.second) }
        return starts.min() to ends.max()
    }

    // ------------------------------------------------------------ 课程类型

    enum class CourseKind(val label: String) { MAJOR("专业课"), PUB("公共课"), ELE("选修课"), EXP("实验课") }

    /** 存储口径的类型键：major / pub / ele / exp（与原型 TCFG.overrides[].type 一致）。 */
    fun kindKey(kind: CourseKind): String = when (kind) {
        CourseKind.MAJOR -> "major"
        CourseKind.PUB -> "pub"
        CourseKind.ELE -> "ele"
        CourseKind.EXP -> "exp"
    }

    /** 未知键不猜，退回按名字推断 —— 脏配置不能静默改掉一整门课的归类。 */
    fun kindOf(key: String): CourseKind? = when (key.trim().lowercase()) {
        "major" -> CourseKind.MAJOR
        "pub" -> CourseKind.PUB
        "ele" -> CourseKind.ELE
        "exp" -> CourseKind.EXP
        else -> null
    }

    /** 单门课的显示口径覆盖（原型 TCFG.overrides）：null 字段就是「没改过，用默认」。 */
    data class CourseLabelOverride(
        val type: String? = null,
        val credits: Double? = null,
        val water: Boolean? = null,
    )

    data class TypeItem(val kind: CourseKind, val lessons: Int, val credits: Double)

    data class TypePortrait(
        val items: List<TypeItem>,
        val totalLessons: Int,
        val totalCredits: Double,
        val majorLessons: Int,
        val softLessons: Int,
        val creditsGold: Double,
        /** 按课名推断出来的**课程门数**（同名多条排课只算一门），不是节数。 */
        val inferredCourses: Int,
    )

    /**
     * 类型卡脚注：在学分来源说明后面追加「其中 N 门按课名推测」。
     * N <= 0 时不追加，保持原文案；推测的门数不能凭空显示成 0。
     */
    fun typeFootnote(creditSource: String, inferredCourses: Int): String =
        if (inferredCourses <= 0) creditSource else "$creditSource；其中 $inferredCourses 门按课名推测"

    /**
     * 课程类型一行的展示文案：「类型 · 来源」，水课口径非空时原样追加在后。
     * 例：专业课 · 推测；选修课 · 手动 · 计入水课。
     * 只有当前选中项才标来源的规则留在调用点，这里只负责拼接。
     */
    fun courseKindLine(
        kind: CourseKind,
        source: CourseKindSource,
        waterText: String = "",
    ): String = kind.label + " · " + source.label + waterText

    /**
     * 去掉课名末尾的教学班号：高等数学Ⅰ（上）(13) → 高等数学Ⅰ（上）。
     *
     * 后缀不一定是纯数字：教务还有 (03A)、(02) 这类写法，字母也要一起削掉，
     * 否则这类课在真实学分表里永远匹配不上。
     */
    fun bareCourseName(name: String): String =
        name.replace(Regex("""[（(]\d+[A-Za-z]?[)）]\s*"""), "").trim()

    /**
     * 原型 typePortrait（L581–614）：
     * 课时按逐条排课 × 各自上课周数累加（与学期进度同口径）；学分是课程级属性，
     * 同名多条排课只计一次；水货默认 = 类型不是专业课，可被单门 water 覆盖解耦。
     */
    fun typePortrait(
        schedule: SemesterSchedule,
        credits: Map<String, Double> = emptyMap(),
        overrides: Map<String, CourseLabelOverride> = emptyMap(),
        totalWeeks: Int = TERM_WEEKS,
    ): TypePortrait {
        data class Agg(var total: Int, val kind: CourseKind, val water: Boolean, val credits: Double)
        val byName = LinkedHashMap<String, Agg>()
        var inferredCourses = 0
        for (c in schedule.items()) {
            val per = lessonsOf(c)
            val wn = weeksWithin(c, max(totalWeeks, 1)).size
            val cur = byName[c.kcm]
            if (cur == null) {
                // 「洞察配置」里用户单门改过类型 / 学分 / 水课口径时以覆盖为准；
                // 覆盖按课名匹配，带教学班后缀的写法也能对上。
                val ov = overrides[c.kcm] ?: overrides[bareCourseName(c.kcm)]
                val resolved = CourseKindResolver.resolve(c.kcm, ov)
                if (resolved.source == CourseKindSource.INFERRED) inferredCourses++
                val kind = resolved.kind
                val real = ov?.credits ?: credits[c.kcm] ?: credits[bareCourseName(c.kcm)]
                byName[c.kcm] = Agg(per * wn, kind, ov?.water ?: (kind != CourseKind.MAJOR), real ?: per.toDouble())
            } else cur.total += per * wn
        }
        var totalLessons = 0
        var totalCredits = 0.0
        var major = 0
        var soft = 0
        val grouped = LinkedHashMap<CourseKind, TypeItem>()
        for (a in byName.values) {
            totalLessons += a.total
            totalCredits += a.credits
            if (a.water) soft += a.total else major += a.total
            val prev = grouped[a.kind]
            grouped[a.kind] = TypeItem(
                a.kind,
                (prev?.lessons ?: 0) + a.total,
                (prev?.credits ?: 0.0) + a.credits,
            )
        }
        return TypePortrait(
            items = grouped.values.sortedByDescending { it.lessons },
            totalLessons = totalLessons,
            totalCredits = totalCredits,
            majorLessons = major,
            softLessons = soft,
            creditsGold = if (totalCredits == 0.0) 0.0 else totalLessons / totalCredits,
            inferredCourses = inferredCourses,
        )
    }
}
