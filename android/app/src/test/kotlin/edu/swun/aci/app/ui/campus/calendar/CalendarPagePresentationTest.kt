package edu.swun.aci.app.ui.campus.calendar

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.calendar.CalendarBoard
import edu.swun.aci.campus.calendar.CalendarBoardBuilder
import edu.swun.aci.campus.calendar.CalendarCourse
import edu.swun.aci.campus.calendar.CalendarCourseSource
import edu.swun.aci.campus.calendar.CalendarFeed
import edu.swun.aci.campus.calendar.CalendarHoliday
import edu.swun.aci.campus.calendar.CalendarLabel
import edu.swun.aci.campus.calendar.CalendarQuery
import edu.swun.aci.campus.calendar.CalendarSource
import edu.swun.aci.campus.calendar.CalendarTerm
import edu.swun.aci.campus.calendar.CalendarTermChoice
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 校历页「board → 文案」的唯一映射（#354）。
 *
 * 页面不重算周次 / 距结课 / 有课日；这里把四态、详情卡、进度与标注都钉在
 * `CalendarBoard` 的字段上。红证明：`Stale` 若被当作 `Fresh`，本文件的
 * [staleContentKeepsNoticeAndRefresh] 会立刻变红。
 */
class CalendarPagePresentationTest {

    private fun date(text: String): LocalDate = LocalDate.parse(text)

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

    private val courses = CalendarCourseSource { date, week ->
        if (date.dayOfWeek == DayOfWeek.MONDAY && week in 1..19) {
            listOf(CalendarCourse("高等数学", "BX-202", "1–2 节", "08:30"))
        } else {
            emptyList()
        }
    }

    private val today = date("2026-12-07")

    private fun stateFor(
        selected: LocalDate = today,
        month: YearMonth = YearMonth.from(selected),
        termId: String? = null,
    ) = CalendarPageState(today = today, month = month, selected = selected, termId = termId)

    private fun readout(
        state: CalendarPageState,
        age: Duration = Duration.ZERO,
    ): Readout<CalendarBoard> = CalendarBoardBuilder.build(
        feed = CalendarFeed.Loaded(source, age),
        query = CalendarQuery(state.today, state.month, state.selected, state.termId),
        courses = courses,
    )

    private fun content(
        state: CalendarPageState = stateFor(),
        age: Duration = Duration.ZERO,
    ): CalendarPageView.Content {
        val view = CalendarPageProjector.project(readout(state, age), state)
        assertTrue("期望 Content，实际 $view", view is CalendarPageView.Content)
        return view as CalendarPageView.Content
    }

    @Test
    fun freshContentMapsBoardOnce() {
        val view = content()
        assertEquals(CalendarPhase.CONTENT, view.phase)
        assertEquals("2026年12月", view.monthLabel)
        assertEquals("2026–2027 秋季学期", view.termLabel)
        assertEquals("第 15 周 · 共 20 周", view.progressText)
        assertEquals(0.75f, view.progressFraction)
        assertNull(view.staleNotice)

        assertEquals("12月7日", view.detail.title)
        assertEquals("第 15 周 · 周一", view.detail.subtitle)
        assertEquals("距结课 34 天", view.detail.tag)
        val body = view.detail.body
        assertTrue("有课日应给课程列表，实际 $body", body is CalendarDetailBody.Courses)
        val row = (body as CalendarDetailBody.Courses).rows.single()
        assertEquals("1–2 节", row.section)
        assertEquals("08:30", row.time)
        assertEquals("高等数学", row.name)
        assertEquals("BX-202", row.room)
        assertEquals("去课表查看第 15 周", view.detail.goToSchedule)
    }

    @Test
    fun staleContentKeepsNoticeAndRefresh() {
        val view = content(age = Duration.ofHours(25))
        assertEquals(CalendarPhase.STALE_CONTENT, view.phase)
        val notice = view.staleNotice
        assertNotNull("Stale 必须带「数据较旧」提示", notice)
        assertEquals("数据较旧 · 25 小时前同步", notice!!.text)
        assertEquals(CalendarActionKind.REFRESH, notice.action.kind)
        assertEquals("刷新", notice.action.label)
    }

    @Test
    fun missingNoDataShowsSyncEmptyState() {
        val state = stateFor()
        val view = CalendarPageProjector.project(
            CalendarBoardBuilder.build(CalendarFeed.NotSynced, state.toQuery(), courses),
            state,
        )
        assertTrue(view is CalendarPageView.Notice)
        val notice = view as CalendarPageView.Notice
        assertEquals(CalendarPhase.NO_DATA, notice.phase)
        assertEquals("暂未同步到校历数据", notice.title)
        assertEquals(CalendarActionKind.SYNC, notice.action.kind)
        assertEquals("重新同步", notice.action.label)
    }

    @Test
    fun failedStatesHaveIndependentCopyAndAction() {
        val state = stateFor()
        val session = CalendarPageProjector.project(
            CalendarBoardBuilder.build(
                CalendarFeed.Failed(ReadoutReason.SESSION),
                state.toQuery(),
                courses,
            ),
            state,
        ) as CalendarPageView.Notice
        assertEquals(CalendarPhase.SESSION_EXPIRED, session.phase)
        assertEquals("需要重新验证校园账号", session.title)
        assertEquals(CalendarActionKind.VERIFY, session.action.kind)
        assertEquals("去验证", session.action.label)

        val transport = CalendarPageProjector.project(
            CalendarBoardBuilder.build(
                CalendarFeed.Failed(ReadoutReason.TRANSPORT),
                state.toQuery(),
                courses,
            ),
            state,
        ) as CalendarPageView.Notice
        assertEquals(CalendarPhase.TRANSPORT_FAILED, transport.phase)
        assertEquals("校历没取到", transport.title)
        assertEquals(CalendarActionKind.RETRY, transport.action.kind)
        assertEquals("重试", transport.action.label)

        val corrupt = CalendarPageProjector.project(
            CalendarBoardBuilder.build(
                CalendarFeed.Failed(ReadoutReason.CORRUPT),
                state.toQuery(),
                courses,
            ),
            state,
        ) as CalendarPageView.Notice
        assertEquals(CalendarPhase.DATA_CORRUPT, corrupt.phase)
        assertEquals(CalendarActionKind.SYNC, corrupt.action.kind)
    }

    @Test
    fun examWeekDetailHasItsOwnCopy() {
        val state = stateFor(
            selected = date("2027-01-11"),
            month = YearMonth.of(2027, 1),
        )
        val detail = content(state).detail
        assertEquals("1月11日", detail.title)
        assertEquals("第 20 周 · 周一", detail.subtitle)
        assertEquals("考试周 · 距放假 7 天", detail.tag)
        assertEquals(CalendarDetailBody.Text("考试周，按考试安排走"), detail.body)
        assertEquals("去课表查看第 20 周", detail.goToSchedule)
    }

    @Test
    fun holidayDetailHasItsOwnCopy() {
        val nationalDay = content(
            stateFor(selected = date("2026-10-01"), month = YearMonth.of(2026, 10)),
        ).detail
        assertEquals("10月1日", nationalDay.title)
        assertEquals("第 5 周 · 周四", nationalDay.subtitle)
        assertEquals("假期中 · 距结课 101 天", nationalDay.tag)
        assertEquals(CalendarDetailBody.Text("国庆假期，好好休息"), nationalDay.body)
        assertEquals("去课表查看第 5 周", nationalDay.goToSchedule)

        val winter = content(
            stateFor(selected = date("2027-01-20"), month = YearMonth.of(2027, 1)),
        ).detail
        assertEquals("寒假", winter.subtitle)
        assertEquals("假期中 · 距下学期开学 33 天", winter.tag)
        assertEquals(CalendarDetailBody.Text("假期中，好好休息"), winter.body)
        assertNull("寒暑假没有周次，不给课表跳转", winter.goToSchedule)
    }

    @Test
    fun noClassDetailSaysNoCourse() {
        val detail = content(
            stateFor(selected = date("2026-12-12")),
        ).detail
        assertEquals("12月12日", detail.title)
        assertEquals("第 15 周 · 周六", detail.subtitle)
        assertEquals("距结课 29 天", detail.tag)
        assertEquals(CalendarDetailBody.Text("当天没有安排课程"), detail.body)
    }


    @Test
    fun unavailableTimetableDoesNotClaimNoClasses() {
        val state = stateFor(selected = date("2027-02-22"), termId = spring.id)
        val missing = CalendarBoardBuilder.build(CalendarFeed.Loaded(source, Duration.ZERO), state.toQuery())
        val view = CalendarPageProjector.project(missing, state) as CalendarPageView.Content
        assertEquals(CalendarDetailBody.Text("尚未取得当日课表"), view.detail.body)
        assertEquals("去课表查看第 1 周", view.detail.goToSchedule)
    }

    @Test
    fun outOfRangeMonthSaysOutOfRangeWithoutNegativeDays() {
        val state = stateFor(
            selected = date("2027-10-01"),
            month = YearMonth.of(2027, 10),
        )
        val view = content(state)
        assertEquals("不在校历范围内", view.detail.subtitle)
        assertEquals("不在校历范围内", view.detail.tag)
        assertEquals(CalendarDetailBody.Text("不在校历范围内"), view.detail.body)
        assertNull(view.detail.goToSchedule)
        assertTrue("范围外不能出现负数天数", !view.detail.tag.contains("-"))
        assertTrue(
            "范围外月份的格子都要标 outOfRange",
            view.weeks.flatMap { it.days }.all { it.outOfRange },
        )
    }

    @Test
    fun annotationsAreMutuallyExclusiveAndTodayDotIsInside() {
        val view = content()
        val days = view.weeks.flatMap { it.days }
        val todayCell = days.first { it.date == today }
        assertEquals(CalendarAnnotationView.CourseDot(insideTodayCircle = true), todayCell.annotation)

        val otherMonday = days.first { it.date == date("2026-12-14") }
        assertEquals(
            CalendarAnnotationView.CourseDot(insideTodayCircle = false),
            otherMonday.annotation,
        )

        val christmas = days.first { it.date == date("2026-12-25") }
        assertEquals(CalendarAnnotationView.HolidayLabel("圣诞"), christmas.annotation)
    }

    @Test
    fun progressOutsideTermSaysNotStartedOrFinished() {
        val before = content(
            stateFor(
                selected = date("2027-02-22"),
                month = YearMonth.of(2027, 2),
                termId = "2026-2027-2",
            ),
        )
        assertEquals("共 20 周 · 未开学", before.progressText)
        assertEquals(0f, before.progressFraction)

        val afterState = stateFor(
            selected = today,
            month = YearMonth.of(2026, 12),
            termId = "2026-2027-1",
        )
        val after = CalendarPageProjector.project(
            CalendarBoardBuilder.build(
                CalendarFeed.Loaded(source, Duration.ZERO),
                CalendarQuery(
                    today = date("2027-03-01"),
                    month = afterState.month,
                    selected = afterState.selected,
                    termId = afterState.termId,
                ),
                courses,
            ),
            afterState.copy(today = date("2027-03-01")),
        ) as CalendarPageView.Content
        assertEquals("共 20 周 · 已结束", after.progressText)
        assertEquals(1f, after.progressFraction)
    }

    @Test
    fun pageStateFollowsPrototypeMonthAndTermRules() {
        var state = stateFor()
        val terms = listOf(
            CalendarTermChoice(autumn.id, autumn.name, autumn.start, autumn.end),
            CalendarTermChoice(spring.id, spring.name, spring.start, spring.end),
        )

        state = state.nextMonth(terms)
        assertEquals(YearMonth.of(2027, 1), state.month)
        assertEquals(date("2027-01-01"), state.selected)
        // 1 月 1 日仍在秋季学期内（第 20 周考试周之后到 1/17），不跳到春季。
        assertEquals("2026-2027-1", state.termId)

        state = state.backToToday(terms)
        assertEquals(YearMonth.of(2026, 12), state.month)
        assertEquals(today, state.selected)
        assertEquals("2026-2027-1", state.termId)

        state = state.nextTerm(terms, activeTermId = "2026-2027-1")
        assertEquals("2026-2027-2", state.termId)
        assertEquals(YearMonth.of(2027, 2), state.month)
        assertEquals(date("2027-02-22"), state.selected)

        state = state.switchTerm(terms.first())
        assertEquals("2026-2027-1", state.termId)
        assertEquals(YearMonth.of(2026, 12), state.month)
        assertEquals(today, state.selected)
    }

    @Test
    fun navigationStateClosesCalendarAndLocatesSchedule() {
        val state = stateFor()
        val detail = (readout(state) as Readout.Fresh).value.detail as Readout.Fresh
        val target = CalendarNavigation.targetOf(detail.value)
        assertNotNull("学期内有周次时必须给出课表目标", target)

        val nav = CalendarNavigationState().goToSchedule(target!!)
        assertEquals(false, nav.calendarVisible)
        assertEquals(edu.swun.aci.app.ui.app.MainTab.SCHEDULE, nav.tab)
        assertEquals(15, nav.scheduleWeek)
        assertEquals("2026-2027-1", nav.scheduleTermId)
        assertEquals("2026–2027 秋季学期", nav.scheduleTermName)
        assertEquals(target, nav.pendingScheduleTarget)

        val consumed = nav.consumeScheduleTarget()
        assertNull(consumed.pendingScheduleTarget)
        assertEquals(edu.swun.aci.app.ui.app.MainTab.SCHEDULE, consumed.tab)

        val winterBoard = (readout(
            stateFor(selected = date("2027-01-20"), month = YearMonth.of(2027, 1)),
        ) as Readout.Fresh).value
        val winterDetail = winterBoard.detail as Readout.Fresh
        assertNull("寒暑假没有周次，不能给课表目标", CalendarNavigation.targetOf(winterDetail.value))
    }
}
