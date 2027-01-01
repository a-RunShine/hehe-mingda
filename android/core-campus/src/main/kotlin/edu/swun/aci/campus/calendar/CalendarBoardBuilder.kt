package edu.swun.aci.campus.calendar

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth

/**
 * 校历 board 的唯一构造入口（#354）。
 *
 * 页面不会自己算周次、距结课天数或有课日：这些值全部在这里一次算好。
 * 四态也在这里收敛：没同步是 `Missing(NO_DATA)`，超过 TTL 是 `Stale`，
 * 取数失败是 `Failed`，学期外日期是 `Missing(OUT_OF_SEMESTER)`。
 */
object CalendarBoardBuilder {

    /**
     * 校历变化很慢，一天内直接复用；超过就标「数据较旧」并给刷新入口。
     * 与空教室 / 成绩的 TTL 不同，是因为校历一学期只变几次。
     */
    val DEFAULT_TTL: Duration = Duration.ofHours(24)

    fun build(
        feed: CalendarFeed,
        query: CalendarQuery,
        courses: CalendarCourseSource = CalendarCourseSource.NONE,
        ttl: Duration = DEFAULT_TTL,
    ): Readout<CalendarBoard> = when (feed) {
        CalendarFeed.NotSynced -> Readout.Missing(ReadoutReason.NO_DATA)
        is CalendarFeed.Failed -> Readout.Failed(feed.reason)
        is CalendarFeed.Loaded -> {
            val board = boardOf(feed.source, query, courses)
            // 时钟回拨时 age 为负：按刚写入处理，不把未来时间戳报成 Stale。
            if (feed.age.isNegative || feed.age <= ttl) {
                Readout.Fresh(board)
            } else {
                Readout.Stale(board, feed.age)
            }
        }
    }

    /**
     * 单日详情。**学期外返回 `Missing(OUT_OF_SEMESTER)`，绝不返回假周次或负数天数。**
     *
     * 红证明：若把 `!source.covers(date)` 这行删掉、直接调用
     * [TeachingWeek.resolveFromTermStart]，2026-08-01 会被算成第 1 周、
     * 2027-09-01 会被夹成第 20 周 —— `CalendarBoardTest` 的学期外断言会变红。
     */
    fun dayDetail(
        source: CalendarSource,
        date: LocalDate,
        courses: CalendarCourseSource = CalendarCourseSource.NONE,
    ): Readout<CalendarDayDetail> {
        if (!source.covers(date)) {
            return Readout.Missing(ReadoutReason.OUT_OF_SEMESTER)
        }
        val containing = source.termAt(date)
        val holiday = source.holidayAt(date)
        if (containing != null) {
            val week = containing.weekOf(date)
                ?: return Readout.Missing(ReadoutReason.OUT_OF_SEMESTER)
            val exam = week >= containing.weeks
            val status = when {
                holiday != null -> CalendarDayStatus.HOLIDAY
                exam -> CalendarDayStatus.EXAM_WEEK
                else -> CalendarDayStatus.TEACHING
            }
            val nextStart = source.nextTermAfter(date)?.start
            val coursesKnown = status != CalendarDayStatus.TEACHING || courses.hasScheduleForTerm(containing.id)
            return Readout.Fresh(
                CalendarDayDetail(
                    date = date,
                    term = containing,
                    status = status,
                    week = week,
                    holidayName = holiday?.name,
                    courses = if (status == CalendarDayStatus.TEACHING && coursesKnown) {
                        courses.coursesOn(date, week)
                    } else {
                        emptyList()
                    },
                    daysToTeachEnd = daysBetween(date, containing.teachEnd),
                    daysToTermStart = null,
                    daysToNextTermStart = nextStart?.let { daysBetween(date, it) },
                    daysToBreak = if (status == CalendarDayStatus.EXAM_WEEK) {
                        daysBetween(date, containing.breakFrom)
                    } else {
                        null
                    },
                    scheduleTarget = CalendarScheduleTarget(week, containing.id, containing.name),
                    coursesKnown = coursesKnown,
                ),
            )
        }

        // 学期之间：寒假 / 暑假 / 未开学。这里同样没有周次。
        val next = source.nextTermAfter(date)
        val term = next ?: source.termFor(date)
        val status = when {
            holiday != null -> CalendarDayStatus.HOLIDAY
            next != null -> CalendarDayStatus.BEFORE_TERM
            else -> CalendarDayStatus.AFTER_TERM
        }
        val nextStart = next?.start ?: term.nextStart
        return Readout.Fresh(
            CalendarDayDetail(
                date = date,
                term = term,
                status = status,
                week = null,
                holidayName = holiday?.name,
                courses = emptyList(),
                daysToTeachEnd = null,
                daysToTermStart = next?.let { daysBetween(date, it.start) },
                daysToNextTermStart = nextStart?.let { daysBetween(date, it) },
                daysToBreak = null,
                scheduleTarget = null,
            ),
        )
    }

    private fun boardOf(
        source: CalendarSource,
        query: CalendarQuery,
        courses: CalendarCourseSource,
    ): CalendarBoard {
        val active = query.termId
            ?.let { id -> source.orderedTerms.firstOrNull { it.id == id } }
            ?: source.termAt(query.today)
            ?: source.nextTermAfter(query.today)
            ?: source.orderedTerms.last()
        val choices = source.orderedTerms.map {
            CalendarTermChoice(it.id, it.name, it.start, it.end)
        }
        return CalendarBoard(
            today = query.today,
            month = query.month,
            selected = query.selected,
            activeTerm = active,
            terms = choices,
            progress = progressOf(active, query.today),
            weeks = monthWeeks(source, active, query, courses),
            detail = dayDetail(source, query.selected, courses),
        )
    }

    private fun progressOf(term: CalendarTerm, today: LocalDate): CalendarProgress {
        val week = term.weekOf(today)
        return when {
            today.isBefore(term.start) -> CalendarProgress(
                phase = CalendarProgressPhase.BEFORE_TERM,
                currentWeek = null,
                totalWeeks = term.weeks,
                fraction = 0f,
            )
            today.isAfter(term.end) -> CalendarProgress(
                phase = CalendarProgressPhase.AFTER_TERM,
                currentWeek = null,
                totalWeeks = term.weeks,
                fraction = 1f,
            )
            else -> CalendarProgress(
                phase = CalendarProgressPhase.IN_TERM,
                currentWeek = week,
                totalWeeks = term.weeks,
                fraction = (week ?: 0).toFloat() / term.weeks,
            )
        }
    }

    private fun monthWeeks(
        source: CalendarSource,
        active: CalendarTerm,
        query: CalendarQuery,
        courses: CalendarCourseSource,
    ): List<CalendarWeekRow> {
        val month = query.month
        val first = month.atDay(1)
        val last = month.atEndOfMonth()
        val startMonday = first.with(DayOfWeek.MONDAY)
        val endSunday = last.with(DayOfWeek.SUNDAY)
        val activeWeekToday = active.weekOf(query.today)
        val rows = ArrayList<CalendarWeekRow>()
        var monday = startMonday
        while (!monday.isAfter(endSunday)) {
            val rowWeek = active.weekOf(monday)
            val days = (0 until 7).map { offset ->
                dayOf(source, monday.plusDays(offset.toLong()), month, query, courses)
            }
            rows.add(
                CalendarWeekRow(
                    monday = monday,
                    week = rowWeek,
                    isCurrentWeek = activeWeekToday != null && rowWeek == activeWeekToday,
                    isExamWeek = rowWeek != null && rowWeek == active.weeks,
                    days = days,
                ),
            )
            monday = monday.plusWeeks(1)
        }
        return rows
    }

    private fun dayOf(
        source: CalendarSource,
        date: LocalDate,
        month: YearMonth,
        query: CalendarQuery,
        courses: CalendarCourseSource,
    ): CalendarDay {
        val inRange = source.covers(date)
        val ownTerm = source.termAt(date)
        val week = ownTerm?.weekOf(date)
        val exam = ownTerm != null && week == ownTerm.weeks
        val holiday = if (inRange) source.holidayAt(date) else null
        val label = if (inRange) source.labelAt(date) else null
        val hasClass = inRange && ownTerm != null && week != null && !exam && holiday == null &&
            date.dayOfWeek.value <= 5 && courses.hasScheduleForTerm(ownTerm.id) &&
            courses.coursesOn(date, week).isNotEmpty()
        return CalendarDay(
            date = date,
            inDisplayedMonth = YearMonth.from(date) == month,
            outOfRange = !inRange,
            isToday = date == query.today,
            isSelected = date == query.selected,
            week = week,
            isExamWeek = exam,
            isHoliday = holiday != null,
            annotation = when {
                // 双标注互斥：节日小字优先，且不再画课程圆点。
                label != null -> CalendarDayAnnotation.HolidayLabel(label)
                hasClass -> CalendarDayAnnotation.CourseDot(
                    insideTodayCircle = date == query.today,
                )
                else -> CalendarDayAnnotation.None
            },
        )
    }
}
