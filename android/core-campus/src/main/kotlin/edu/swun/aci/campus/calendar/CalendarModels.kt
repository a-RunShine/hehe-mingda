package edu.swun.aci.campus.calendar

import edu.swun.aci.signer.TeachingWeek
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * 校历的纯计算模型（#354）。
 *
 * ## 边界
 *
 * - 不读墙钟：今天、选中日、显示月份都由调用方传入；
 * - 周次只走 [TeachingWeek.resolveFromTermStart]，不在校历里另写一套「除以 7」；
 * - 学期外不伪造周次：日期不在学期内时返回
 *   [edu.swun.aci.campus.Readout.Missing] 且原因是 `OUT_OF_SEMESTER`；
 * - 有课日判断只看「学期内、非考试周、非法定假期、周一至周五、课表有条目」，
 *   与课表页同口径。
 */

/** 一个学期的起止。`start` 必须是周一：周次列按整周画，起始日歪一天整列都会错。 */
data class CalendarTerm(
    val id: String,
    /** 学期胶囊上的名字，例如 `2026–2027 秋季学期`。 */
    val name: String,
    /** 第 1 周周一。 */
    val start: LocalDate,
    /** 总周数；最后一周是考试周。 */
    val weeks: Int,
    /**
     * 下一学期第 1 周周一。用于把寒暑假算进校历覆盖范围；
     * 最后一学期没有下一学期时留 null，覆盖范围只到本学期最后一天。
     */
    val nextStart: LocalDate? = null,
) {

    init {
        require(id.isNotBlank()) { "学期 id 不能为空" }
        require(name.isNotBlank()) { "学期名不能为空" }
        require(start.dayOfWeek == DayOfWeek.MONDAY) {
            "学期起始日必须是周一，实际是 $start（${start.dayOfWeek}）"
        }
        require(weeks in 1..TeachingWeek.MAX_TEACHING_WEEK) {
            "学期总周数必须落在 1–${TeachingWeek.MAX_TEACHING_WEEK}，实际 $weeks"
        }
        require(nextStart == null || nextStart.isAfter(start)) {
            "下一学期必须晚于本学期：$nextStart"
        }
    }

    /** 学期最后一天（第 `weeks` 周周日）。 */
    val end: LocalDate get() = start.plusDays(weeks * 7L - 1)

    /** 考试周第一天（最后一周周一）。 */
    val examStart: LocalDate get() = start.plusDays((weeks - 1) * 7L)

    /** 结课日（考试周前一天，即第 `weeks - 1` 周周日）。 */
    val teachEnd: LocalDate get() = examStart.minusDays(1)

    /** 放假第一天。 */
    val breakFrom: LocalDate get() = end.plusDays(1)

    /** 日期是否落在本学期（含考试周）。 */
    fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(end)

    /** 该日期在本学期的第几周；不在学期内返回 null。 */
    fun weekOf(date: LocalDate): Int? =
        if (contains(date)) TeachingWeek.resolveFromTermStart(start, date, weeks) else null
}

/** 假期，闭区间。寒假 / 暑假也用它表达，名字决定详情卡的文案。 */
data class CalendarHoliday(
    val name: String,
    val from: LocalDate,
    val to: LocalDate,
) {

    init {
        require(name.isNotBlank()) { "假期名不能为空" }
        require(!to.isBefore(from)) { "假期结束日不能早于开始日：$from..$to" }
    }

    fun contains(date: LocalDate): Boolean = !date.isBefore(from) && !date.isAfter(to)
}

/** 日期下方的小字标注，例如 `10/1 国庆`。有标注的日期不再画课程圆点。 */
data class CalendarLabel(val date: LocalDate, val text: String) {

    init {
        require(text.isNotBlank()) { "标注文字不能为空" }
    }
}

/**
 * 校历来源：学期、假期与节日标注。
 *
 * 学期必须按开始日排序且互不重叠；覆盖范围从第一学期第 1 周到最后一学期
 * 下一学期开学前一天（没有下一学期时到本学期最后一天）。范围外返回
 * `Missing(OUT_OF_SEMESTER)`，不返回负数天数。
 */
data class CalendarSource(
    val terms: List<CalendarTerm>,
    val holidays: List<CalendarHoliday> = emptyList(),
    val labels: List<CalendarLabel> = emptyList(),
) {

    init {
        require(terms.isNotEmpty()) { "校历至少要有一个学期" }
        require(terms.map { it.id }.distinct().size == terms.size) { "学期 id 不能重复" }
        val ordered = terms.sortedBy { it.start }
        for (i in 1 until ordered.size) {
            require(ordered[i - 1].end.isBefore(ordered[i].start)) {
                "学期重叠：${ordered[i - 1].id} 与 ${ordered[i].id}"
            }
        }
    }

    /** 按开始日排序后的学期，页面的学期胶囊按这个顺序循环。 */
    val orderedTerms: List<CalendarTerm> get() = terms.sortedBy { it.start }

    /** 校历覆盖范围的第一天。 */
    val coverageStart: LocalDate get() = orderedTerms.first().start

    /** 校历覆盖范围的最后一天。 */
    val coverageEnd: LocalDate
        get() = orderedTerms.last().nextStart?.minusDays(1) ?: orderedTerms.last().end

    fun covers(date: LocalDate): Boolean =
        !date.isBefore(coverageStart) && !date.isAfter(coverageEnd)

    fun termAt(date: LocalDate): CalendarTerm? =
        orderedTerms.firstOrNull { it.contains(date) }

    fun nextTermAfter(date: LocalDate): CalendarTerm? =
        orderedTerms.firstOrNull { it.start.isAfter(date) }

    /**
     * 日期归到哪个学期：学期内就是它自己；学期之间归下一学期；最后一段归最后一学期。
     * 只用于画详情卡，不用于周次；周次必须来自 [termAt]。
     */
    fun termFor(date: LocalDate): CalendarTerm =
        termAt(date) ?: nextTermAfter(date) ?: orderedTerms.last()

    fun holidayAt(date: LocalDate): CalendarHoliday? =
        holidays.firstOrNull { it.contains(date) }

    fun labelAt(date: LocalDate): String? =
        labels.firstOrNull { it.date == date }?.text
}

/** 课表来源给出的一节课。颜色不在核心层决定，页面按课程名复用课表的配色。 */
data class CalendarCourse(
    val name: String,
    val room: String,
    val section: String,
    val time: String,
)

/**
 * 某天某周有哪些课。真实装配由 `:app` 用课表缓存 + `WeekResolver` 实现；
 * 核心层只调用它，不自己解析 `zcmc` / `skzc`。
 */
fun interface CalendarCourseSource {

    fun coursesOn(date: LocalDate, week: Int): List<CalendarCourse>

    /** True only when this source can answer the requested term. */
    fun hasScheduleForTerm(termId: String): Boolean = true

    companion object {
        /** No schedule has been obtained; an empty result is not evidence of no classes. */
        val NONE: CalendarCourseSource = object : CalendarCourseSource {
            override fun coursesOn(date: LocalDate, week: Int): List<CalendarCourse> = emptyList()
            override fun hasScheduleForTerm(termId: String): Boolean = false
        }
    }
}

/** 校历页的查询条件。今天、月份、选中日都是输入，模块不读墙钟。 */
data class CalendarQuery(
    val today: LocalDate,
    val month: YearMonth,
    val selected: LocalDate,
    /** 顶部学期胶囊选中的学期；null 表示按 [today] 自动选。 */
    val termId: String? = null,
)

/**
 * 取数结果。四态与其它校园只读工具一致，但校历不需要 `Session` / `Transport`
 * 以外的失败原因。
 */
sealed interface CalendarFeed {

    /** 还没同步过。 */
    data object NotSynced : CalendarFeed

    /** 有数据；[age] 由调用方按缓存时间算好，模块不读钟。 */
    data class Loaded(val source: CalendarSource, val age: Duration) : CalendarFeed

    /** 取数失败。 */
    data class Failed(val reason: edu.swun.aci.campus.ReadoutReason) : CalendarFeed
}

/** 顶部学期胶囊的一格。 */
data class CalendarTermChoice(
    val id: String,
    val name: String,
    val start: LocalDate,
    val end: LocalDate,
)

/** 进度条的阶段。学期外不说周次，只说未开学 / 已结束。 */
enum class CalendarProgressPhase { IN_TERM, BEFORE_TERM, AFTER_TERM }

/** `第 15 周 · 共 20 周` 的原始数据；文案由页面层映射。 */
data class CalendarProgress(
    val phase: CalendarProgressPhase,
    val currentWeek: Int?,
    val totalWeeks: Int,
    val fraction: Float,
)

/**
 * 日期格的第二个标注。**只能有一个**：有节日小字就不画课程圆点；
 * 今天的课程圆点画在实心圆内，不在圈外再画一个。
 */
sealed interface CalendarDayAnnotation {

    data object None : CalendarDayAnnotation

    data class CourseDot(val insideTodayCircle: Boolean) : CalendarDayAnnotation

    data class HolidayLabel(val text: String) : CalendarDayAnnotation
}

/** 月历里的一格。 */
data class CalendarDay(
    val date: LocalDate,
    val inDisplayedMonth: Boolean,
    val outOfRange: Boolean,
    val isToday: Boolean,
    val isSelected: Boolean,
    val week: Int?,
    val isExamWeek: Boolean,
    val isHoliday: Boolean,
    val annotation: CalendarDayAnnotation,
)

/** 月历里的一行：左侧周次 + 七天。 */
data class CalendarWeekRow(
    val monday: LocalDate,
    /** 相对当前选中学期的周次；学期外为 null，页面显示「假」。 */
    val week: Int?,
    val isCurrentWeek: Boolean,
    val isExamWeek: Boolean,
    val days: List<CalendarDay>,
)

/** 详情卡里的一天是什么性质。 */
enum class CalendarDayStatus {
    /** 正常教学日（可能没课）。 */
    TEACHING,

    /** 考试周：没有常规课。 */
    EXAM_WEEK,

    /** 法定假期或寒暑假。 */
    HOLIDAY,

    /** 学期之间、还没开学。 */
    BEFORE_TERM,

    /** 最后一学期结束后的假期。 */
    AFTER_TERM,
}

/** 「去课表查看第 X 周」的目标。 */
data class CalendarScheduleTarget(
    val week: Int,
    val termId: String,
    val termName: String,
)

/**
 * 选中日期的详情。日期在学期外时不会构造它：调用方拿到的是
 * `Readout.Missing(OUT_OF_SEMESTER)`。
 *
 * 所有天数都已经夹到非负：考试周里 `daysToTeachEnd` 是 0，不会出现「距结课 -3 天」。
 */
data class CalendarDayDetail(
    val date: LocalDate,
    val term: CalendarTerm,
    val status: CalendarDayStatus,
    /** 学期内才有周次；寒暑假与未开学为 null。 */
    val week: Int?,
    val holidayName: String?,
    val courses: List<CalendarCourse>,
    /** 距结课天数，仅学期内有值，且不小于 0。 */
    val daysToTeachEnd: Int?,
    /** 距开学天数，仅未开学时有值。 */
    val daysToTermStart: Int?,
    /** 距下学期开学天数，寒暑假有值。 */
    val daysToNextTermStart: Int?,
    /** 考试周距放假天数。 */
    val daysToBreak: Int?,
    /** 有周次时才给「去课表查看第 X 周」。 */
    val scheduleTarget: CalendarScheduleTarget?,
    /** False when the selected teaching day's timetable is unavailable or belongs to another term. */
    val coursesKnown: Boolean = true,
)

/** 月历整卡。 */
data class CalendarBoard(
    val today: LocalDate,
    val month: YearMonth,
    val selected: LocalDate,
    val activeTerm: CalendarTerm,
    val terms: List<CalendarTermChoice>,
    val progress: CalendarProgress,
    val weeks: List<CalendarWeekRow>,
    /** 选中日期的详情；学期外是 `Missing(OUT_OF_SEMESTER)`。 */
    val detail: edu.swun.aci.campus.Readout<CalendarDayDetail>,
)

/** 两个日期之间的整天数，负值夹到 0。 */
internal fun daysBetween(from: LocalDate, to: LocalDate): Int =
    ChronoUnit.DAYS.between(from, to).toInt().coerceAtLeast(0)
