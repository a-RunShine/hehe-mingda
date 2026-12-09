package edu.swun.aci.campus.calendar

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.signer.TeachingWeek
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 校历 board 的边界契约（#354）。
 *
 * 这些用例的重点不是「能画出日历」，而是三件容易安静坏掉的事：
 * 1. 学期外**不能**被算成一个假周次；
 * 2. 考试周、假期、有课日的判定必须各归各；
 * 3. `Stale` 不能冒充 `Fresh`。
 */
class CalendarBoardTest {

    private val autumn = CalendarTerm(
        id = "2026-2027-1",
        name = "2026–2027 秋季学期",
        start = date("2026-08-31"),
        weeks = 20,
        nextStart = date("2027-02-22"),
    )

    private val spring = CalendarTerm(
        id = "2026-2027-2",
        name = "2026–2027 春季学期",
        start = date("2027-02-22"),
        weeks = 20,
        nextStart = date("2027-08-30"),
    )

    private val source = CalendarSource(
        terms = listOf(autumn, spring),
        holidays = listOf(
            CalendarHoliday("国庆", date("2026-10-01"), date("2026-10-07")),
            CalendarHoliday("元旦", date("2027-01-01"), date("2027-01-03")),
            CalendarHoliday("寒假", date("2027-01-18"), date("2027-02-21")),
            CalendarHoliday("暑假", date("2027-07-12"), date("2027-08-29")),
        ),
        labels = listOf(
            CalendarLabel(date("2026-10-01"), "国庆"),
            CalendarLabel(date("2026-12-25"), "圣诞"),
            CalendarLabel(date("2027-01-01"), "元旦"),
            CalendarLabel(date("2027-01-18"), "寒假"),
        ),
    )

    /** 只在秋季前 19 周的周一有课；考试周（第 20 周）没有任何常规课。 */
    private val courses = CalendarCourseSource { date, week ->
        if (date.dayOfWeek == DayOfWeek.MONDAY && week in 1..19) {
            listOf(CalendarCourse("高等数学", "BX-202", "1–2 节", "08:30"))
        } else {
            emptyList()
        }
    }

    private fun date(text: String): LocalDate = LocalDate.parse(text)

    private fun query(
        selected: LocalDate,
        month: YearMonth = YearMonth.from(selected),
        today: LocalDate = date("2026-12-07"),
        termId: String? = null,
    ) = CalendarQuery(today = today, month = month, selected = selected, termId = termId)

    private fun freshBoard(
        selected: LocalDate = date("2026-12-07"),
        month: YearMonth = YearMonth.from(selected),
        today: LocalDate = date("2026-12-07"),
        termId: String? = null,
        age: Duration = Duration.ZERO,
    ): CalendarBoard {
        val readout = CalendarBoardBuilder.build(
            feed = CalendarFeed.Loaded(source, age),
            query = query(selected, month, today, termId),
            courses = courses,
        )
        assertTrue(readout is Readout.Fresh, "期望 Fresh，实际 $readout")
        return (readout as Readout.Fresh).value
    }

    private fun <T> Readout<T>.missingReason(): ReadoutReason {
        assertTrue(this is Readout.Missing, "期望 Missing，实际 $this")
        return (this as Readout.Missing).reason
    }

    @Test
    @DisplayName("学期外日期返回 Missing(OUT_OF_SEMESTER)，不返回假周次")
    fun outOfSemesterIsMissingNotFakeWeek() {
        val before = LocalDate.parse("2026-08-01")
        val after = LocalDate.parse("2027-10-01")

        assertEquals(
            ReadoutReason.OUT_OF_SEMESTER,
            CalendarBoardBuilder.dayDetail(source, before, courses).missingReason(),
        )
        assertEquals(
            ReadoutReason.OUT_OF_SEMESTER,
            CalendarBoardBuilder.dayDetail(source, after, courses).missingReason(),
        )

        // 红证明：如果实现跳过 covers(date) 直接套 TeachingWeek，会得到下面两个假周次。
        // 这两个值本身是对的（函数只负责夹到 1..20），但它们**不是**校历该给出的事实。
        assertEquals(1, TeachingWeek.resolveFromTermStart(autumn.start, before, autumn.weeks))
        assertEquals(20, TeachingWeek.resolveFromTermStart(autumn.start, after, autumn.weeks))
    }

    @Test
    @DisplayName("覆盖范围到下一学期开学前一天；再往后是 Missing")
    fun coverageEndsBeforeNextTermStart() {
        // 2027-08-29 是春季学期暑假的最后一天，仍在覆盖范围内。
        val lastCovered = CalendarBoardBuilder.dayDetail(source, date("2027-08-29"), courses)
        assertTrue(lastCovered is Readout.Fresh, "暑假最后一天应仍在覆盖范围：$lastCovered")

        // 2027-08-30 是下一学期开学日，但本学期没有登记它，覆盖到此为止。
        assertEquals(
            ReadoutReason.OUT_OF_SEMESTER,
            CalendarBoardBuilder.dayDetail(source, date("2027-08-30"), courses).missingReason(),
        )
    }

    @Test
    @DisplayName("考试周没有常规课，但周次和去课表目标仍然正确")
    fun examWeekHasNoRegularCourses() {
        val detail = (CalendarBoardBuilder.dayDetail(source, date("2027-01-11"), courses)
            as Readout.Fresh).value
        assertEquals(CalendarDayStatus.EXAM_WEEK, detail.status)
        assertEquals(20, detail.week)
        assertTrue(detail.courses.isEmpty(), "考试周不应有常规课：${detail.courses}")
        assertEquals(7, detail.daysToBreak)
        assertEquals(20, detail.scheduleTarget?.week)
        assertEquals("2026-2027-1", detail.scheduleTarget?.termId)
    }

    @Test
    @DisplayName("国庆与寒假都是假期：不排课，天数为非负")
    fun holidaysAreHolidays() {
        val nationalDay = (CalendarBoardBuilder.dayDetail(source, date("2026-10-01"), courses)
            as Readout.Fresh).value
        assertEquals(CalendarDayStatus.HOLIDAY, nationalDay.status)
        assertEquals(5, nationalDay.week)
        assertEquals("国庆", nationalDay.holidayName)
        assertTrue(nationalDay.courses.isEmpty())
        assertTrue((nationalDay.daysToTeachEnd ?: -1) >= 0, "距结课不能是负数")

        val winter = (CalendarBoardBuilder.dayDetail(source, date("2027-01-20"), courses)
            as Readout.Fresh).value
        assertEquals(CalendarDayStatus.HOLIDAY, winter.status)
        assertEquals(null, winter.week)
        assertEquals("寒假", winter.holidayName)
        assertEquals(33, winter.daysToNextTermStart)
        assertEquals(null, winter.daysToTeachEnd)
        assertEquals(null, winter.scheduleTarget)
    }

    @Test
    @DisplayName("有课日：学期内、非考试周、非假期、工作日、课表有条目")
    fun classDayNeedsTermWeekdayAndCourse() {
        val monday = (CalendarBoardBuilder.dayDetail(source, date("2026-12-07"), courses)
            as Readout.Fresh).value
        assertEquals(CalendarDayStatus.TEACHING, monday.status)
        assertEquals(15, monday.week)
        assertEquals(1, monday.courses.size)
        // 2026-12-07 距结课日 2027-01-10 是 34 天。
        assertEquals(34, monday.daysToTeachEnd)
        assertEquals(15, monday.scheduleTarget?.week)

        val saturday = (CalendarBoardBuilder.dayDetail(source, date("2026-12-12"), courses)
            as Readout.Fresh).value
        assertEquals(CalendarDayStatus.TEACHING, saturday.status)
        assertTrue(saturday.courses.isEmpty(), "周六没有课表条目")

        val holidayMonday = (CalendarBoardBuilder.dayDetail(source, date("2026-10-05"), courses)
            as Readout.Fresh).value
        assertEquals(CalendarDayStatus.HOLIDAY, holidayMonday.status)
        assertTrue(holidayMonday.courses.isEmpty(), "国庆假期不排课")
    }

    @Test
    @DisplayName("双标注互斥：节日小字覆盖课程圆点")
    fun holidayLabelSuppressesCourseDot() {
        // 2026-12-25 是周五，课表来源会给周一以外的这一天返回空；改用每天都给课的来源证明「有课也不画点」。
        val everyWeekday = CalendarCourseSource { date, week ->
            if (date.dayOfWeek.value <= 5 && week in 1..19) {
                listOf(CalendarCourse("大学英语", "H-302", "5–6 节", "14:00"))
            } else {
                emptyList()
            }
        }
        val board = (CalendarBoardBuilder.build(
            CalendarFeed.Loaded(source, Duration.ZERO),
            query(date("2026-12-25")),
            everyWeekday,
        ) as Readout.Fresh).value
        val day = board.weeks.flatMap { it.days }.first { it.date == date("2026-12-25") }
        assertEquals(CalendarDayAnnotation.HolidayLabel("圣诞"), day.annotation)

        val classDay = board.weeks.flatMap { it.days }.first { it.date == date("2026-12-24") }
        assertTrue(classDay.annotation is CalendarDayAnnotation.CourseDot, "12/24 应有课程圆点")
    }

    @Test
    @DisplayName("今天只在实心圆内画点：annotation 只有一份，insideTodayCircle=true")
    fun todayDotIsInsideCircleOnly() {
        val board = freshBoard(selected = date("2026-12-07"), today = date("2026-12-07"))
        val today = board.weeks.flatMap { it.days }.first { it.date == date("2026-12-07") }
        assertEquals(
            CalendarDayAnnotation.CourseDot(insideTodayCircle = true),
            today.annotation,
        )
        // 结构上只有一个 annotation，不存在「圈内一份 + 圈外再画一份」的第二个字段。
        val otherClassDay = board.weeks.flatMap { it.days }.first { it.date == date("2026-12-14") }
        assertEquals(
            CalendarDayAnnotation.CourseDot(insideTodayCircle = false),
            otherClassDay.annotation,
        )
    }

    @Test
    @DisplayName("今天没课时不画圆点")
    fun todayWithoutClassHasNoDot() {
        val board = freshBoard(selected = date("2026-12-12"), today = date("2026-12-12"))
        val today = board.weeks.flatMap { it.days }.first { it.date == date("2026-12-12") }
        assertEquals(CalendarDayAnnotation.None, today.annotation)
        assertEquals(true, today.isToday)
    }

    @Test
    @DisplayName("月历按整周铺满：2026 年 8 月是 6 行 × 7 天")
    fun monthGridIsWholeWeeks() {
        val board = freshBoard(
            selected = date("2026-08-01"),
            month = YearMonth.of(2026, 8),
            today = date("2026-08-01"),
        )
        assertEquals(6, board.weeks.size)
        assertEquals(date("2026-07-27"), board.weeks.first().monday)
        assertEquals(date("2026-09-06"), board.weeks.last().monday.plusDays(6))
        assertTrue(board.weeks.all { it.days.size == 7 })
        // 7 月 27 日不在 8 月，也不是本月格。
        assertEquals(false, board.weeks.first().days.first().inDisplayedMonth)
    }

    @Test
    @DisplayName("周次列相对选中学期：春季 2 月里，2/1 那行是「假」，2/22 是第 1 周")
    fun weekColumnFollowsActiveTerm() {
        val board = freshBoard(
            selected = date("2027-02-22"),
            month = YearMonth.of(2027, 2),
            today = date("2026-12-07"),
            termId = "2026-2027-2",
        )
        val firstRow = board.weeks.first { it.monday == date("2027-02-01") }
        assertEquals(null, firstRow.week)
        val springRow = board.weeks.first { it.monday == date("2027-02-22") }
        assertEquals(1, springRow.week)
        assertEquals(false, springRow.isCurrentWeek, "今天还在秋季学期，春季不算当前周")
    }

    @Test
    @DisplayName("进度：秋季第 15 周 / 共 20 周；春季未开学")
    fun progressFollowsActiveTerm() {
        val autumnBoard = freshBoard(today = date("2026-12-07"))
        assertEquals(CalendarProgressPhase.IN_TERM, autumnBoard.progress.phase)
        assertEquals(15, autumnBoard.progress.currentWeek)
        assertEquals(20, autumnBoard.progress.totalWeeks)
        assertEquals(0.75f, autumnBoard.progress.fraction)

        val springBoard = freshBoard(
            selected = date("2027-02-22"),
            month = YearMonth.of(2027, 2),
            today = date("2026-12-07"),
            termId = "2026-2027-2",
        )
        assertEquals(CalendarProgressPhase.BEFORE_TERM, springBoard.progress.phase)
        assertEquals(null, springBoard.progress.currentWeek)
        assertEquals(0f, springBoard.progress.fraction)
    }

    @Test
    @DisplayName("四态：没同步 / 失败 / Fresh / Stale 互不冒充")
    fun fourStatesDoNotImpersonate() {
        val missing = CalendarBoardBuilder.build(
            CalendarFeed.NotSynced,
            query(date("2026-12-07")),
            courses,
        )
        assertEquals(ReadoutReason.NO_DATA, missing.missingReason())

        val failed = CalendarBoardBuilder.build(
            CalendarFeed.Failed(ReadoutReason.SESSION),
            query(date("2026-12-07")),
            courses,
        )
        assertTrue(failed is Readout.Failed, "期望 Failed，实际 $failed")
        assertEquals(ReadoutReason.SESSION, (failed as Readout.Failed).reason)

        val ttl = CalendarBoardBuilder.DEFAULT_TTL
        val fresh = CalendarBoardBuilder.build(
            CalendarFeed.Loaded(source, ttl),
            query(date("2026-12-07")),
            courses,
        )
        assertTrue(fresh is Readout.Fresh, "TTL 边界应仍是 Fresh，实际 $fresh")

        val stale = CalendarBoardBuilder.build(
            CalendarFeed.Loaded(source, ttl.plusSeconds(1)),
            query(date("2026-12-07")),
            courses,
        )
        // 红证明：把 Stale 当 Fresh 时，这条断言会变红；只差 1 秒也必须是 Stale。
        assertTrue(stale is Readout.Stale, "超过 TTL 1 秒必须是 Stale，实际 $stale")
        assertEquals(ttl.plusSeconds(1), (stale as Readout.Stale).age)
    }

    @Test
    @DisplayName("时钟回拨（age 为负）按刚写入处理，不报 Stale")
    fun negativeAgeIsFresh() {
        val readout = CalendarBoardBuilder.build(
            CalendarFeed.Loaded(source, Duration.ofSeconds(-5)),
            query(date("2026-12-07")),
            courses,
        )
        assertTrue(readout is Readout.Fresh, "负 age 应视为刚写入，实际 $readout")
    }

    @Test
    @DisplayName("校历来源校验：学期重叠直接拒绝")
    fun overlappingTermsAreRejected() {
        val overlapping = runCatching {
            CalendarSource(
                terms = listOf(
                    autumn,
                    autumn.copy(id = "overlap", start = date("2027-01-04")),
                ),
            )
        }
        assertTrue(overlapping.isFailure, "重叠学期必须被拒绝")
    }
}
