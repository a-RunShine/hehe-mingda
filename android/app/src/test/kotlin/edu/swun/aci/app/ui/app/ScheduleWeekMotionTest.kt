package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.ScheduleGridPlanner
import edu.swun.aci.signer.SemesterSchedule
import java.time.LocalDate
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 课表翻周动效纯逻辑：方向判定、边界拦截、pager 页码换算、景深缩放、滚轮标题、
 * 减弱动画降级，以及「隐藏非本周课程」与「预览其他学期」的显示过滤。
 */
class ScheduleWeekMotionTest {

    private fun course(
        name: String,
        day: Int,
        start: String,
        end: String,
        weeks: String,
    ) = CourseScheduleItem(
        kcm = name,
        kch = "TEST-" + name,
        jasmc = "BX-202",
        skxq = day,
        ksjc = start,
        jsjc = end,
        zcmc = weeks,
        jsxm = "测试教师",
    )

    @Test
    fun `方向判定区分下一周上一周与原地`() {
        assertEquals(WeekTurnDirection.NEXT, weekTurnDirection(5, 6))
        assertEquals(WeekTurnDirection.PREVIOUS, weekTurnDirection(5, 4))
        assertEquals(WeekTurnDirection.NONE, weekTurnDirection(5, 5))
        assertEquals(WeekTurnDirection.NEXT, weekTurnDirection(1, 2))
        assertEquals(WeekTurnDirection.PREVIOUS, weekTurnDirection(20, 19))
        assertEquals(1, WeekTurnDirection.NEXT.step)
        assertEquals(-1, WeekTurnDirection.PREVIOUS.step)
        assertEquals(0, WeekTurnDirection.NONE.step)
    }

    @Test
    fun `相邻周步进播放 240 毫秒翻页，减弱动画直接落位`() {
        val next = weekTurnPlan(fromWeek = 5, toWeek = 6, reducedMotion = false)
        assertTrue(next.animated)
        assertEquals(WeekTurnDirection.NEXT, next.direction)
        assertEquals(240, next.durationMs)
        assertTrue("切周时长应在 220–260ms", next.durationMs in 220..260)

        val prev = weekTurnPlan(fromWeek = 5, toWeek = 4, reducedMotion = false)
        assertTrue(prev.animated)
        assertEquals(WeekTurnDirection.PREVIOUS, prev.direction)
        assertEquals(240, prev.durationMs)

        val reduced = weekTurnPlan(fromWeek = 5, toWeek = 6, reducedMotion = true)
        assertFalse(reduced.animated)
        assertEquals(0, reduced.durationMs)
        assertEquals(WeekTurnDirection.NONE, reduced.direction)
    }

    @Test
    fun `跨多周跳转与原地不变都不播放翻页`() {
        val jump = weekTurnPlan(fromWeek = 3, toWeek = 10, reducedMotion = false)
        assertFalse(jump.animated)
        assertEquals(0, jump.durationMs)

        val same = weekTurnPlan(fromWeek = 5, toWeek = 5, reducedMotion = false)
        assertFalse(same.animated)
        assertEquals(0, same.durationMs)
    }

    @Test
    fun `pager 页码与展示周次双向对应且越界夹边`() {
        assertEquals(18, pagerPageCount(18))
        assertEquals(1, pagerPageCount(0))
        assertEquals(1, pagerPageCount(-3))

        assertEquals(0, pagerPageForWeek(1, 18))
        assertEquals(5, pagerPageForWeek(6, 18))
        assertEquals(17, pagerPageForWeek(18, 18))
        assertEquals("周次越界夹到末周", 17, pagerPageForWeek(99, 18))
        assertEquals("周次小于 1 夹到第 1 周", 0, pagerPageForWeek(0, 18))
        assertEquals("只有 1 周时只有 0 页", 0, pagerPageForWeek(5, 1))

        assertEquals(1, pagerWeekForPage(0, 18))
        assertEquals(6, pagerWeekForPage(5, 18))
        assertEquals(18, pagerWeekForPage(17, 18))
        assertEquals("页码越界夹到末周", 18, pagerWeekForPage(99, 18))
        assertEquals("页码为负夹到第 1 周", 1, pagerWeekForPage(-2, 18))

        // 往返一致：1..maxWeek 每一周都能回到自己。
        for (week in 1..18) {
            assertEquals(week, pagerWeekForPage(pagerPageForWeek(week, 18), 18))
        }
    }

    @Test
    fun `连续周位置按页码加偏移线性插值`() {
        assertEquals(1f, pagerWeekPosition(currentPage = 0, pageOffsetFraction = 0f), 0.0001f)
        assertEquals(5.5f, pagerWeekPosition(currentPage = 4, pageOffsetFraction = 0.5f), 0.0001f)
        assertEquals(4.25f, pagerWeekPosition(currentPage = 4, pageOffsetFraction = -0.75f), 0.0001f)
        // 跨过半页后 currentPage 已翻到下一页、偏移取负，位置仍连续（5.5）。
        assertEquals(5.5f, pagerWeekPosition(currentPage = 5, pageOffsetFraction = -0.5f), 0.0001f)
        assertEquals(1f, pagerWeekPosition(currentPage = 0, pageOffsetFraction = Float.NaN), 0.0001f)
        // 连续位置交给 weekTurnFrame 时，整数落位不产生上页。
        val settled = weekTurnFrame(pagerWeekPosition(4, 0f), 1, 18)
        assertEquals(5, settled.lowerWeek)
        assertEquals(6, settled.upperWeek)
        assertTrue(settled.settled)
    }

    @Test
    fun `相邻页景深缩放为 0_97 且减弱动画不平移不缩放`() {
        assertEquals(1f, pagerPageDepthScale(0f, reducedMotion = false), 0.0001f)
        assertEquals(
            0.97f,
            pagerPageDepthScale(1f, reducedMotion = false),
            0.0001f,
        )
        assertEquals(
            0.97f,
            pagerPageDepthScale(-1f, reducedMotion = false),
            0.0001f,
        )
        val mid = pagerPageDepthScale(0.5f, reducedMotion = false)
        assertTrue("半页处缩放应在 1 与 0.97 之间：$mid", abs(mid - 0.985f) < 0.001f)
        // 超过一页仍按 0.97 夹住，不会继续缩到发虚。
        assertEquals(0.97f, pagerPageDepthScale(3f, reducedMotion = false), 0.0001f)
        assertEquals(1f, pagerPageDepthScale(0.7f, reducedMotion = false, adjacentScale = 1f), 0.0001f)
        // 减弱动画时所有页恒为 1。
        for (offset in listOf(-2f, -1f, -0.5f, 0f, 0.5f, 1f, 2f)) {
            assertEquals(1f, pagerPageDepthScale(offset, reducedMotion = true), 0.0001f)
        }
        // NaN 偏移按最大页距处理，不产生 NaN。
        assertEquals(0.97f, pagerPageDepthScale(Float.NaN, reducedMotion = false), 0.0001f)
    }

    @Test
    fun `连续周位置拆成相邻两周与进度`() {
        val exact = weekTurnFrame(position = 5f, minWeek = 1, maxWeek = 18)
        assertEquals(5, exact.lowerWeek)
        assertEquals(6, exact.upperWeek)
        assertEquals(0f, exact.fraction, 0.0001f)
        assertTrue(exact.settled)

        val mid = weekTurnFrame(position = 5.4f, minWeek = 1, maxWeek = 18)
        assertEquals(5, mid.lowerWeek)
        assertEquals(6, mid.upperWeek)
        assertEquals(0.4f, mid.fraction, 0.0001f)
        assertFalse(mid.settled)

        val last = weekTurnFrame(position = 18f, minWeek = 1, maxWeek = 18)
        assertEquals(18, last.lowerWeek)
        assertEquals("末周整数落位不应指向第 19 周", 18, last.upperWeek)
        assertTrue(last.settled)

        val first = weekTurnFrame(position = 1f, minWeek = 1, maxWeek = 18)
        assertEquals(1, first.lowerWeek)
        assertEquals(2, first.upperWeek)
        assertTrue(first.settled)
    }

    @Test
    fun `周次标题上下滚轮且减弱动画直切`() {
        val lowerStart = weekTitleVisual(isLowerTitle = true, fraction = 0f, reducedMotion = false)
        assertEquals(0f, lowerStart.verticalFraction, 0.0001f)
        assertEquals(1f, lowerStart.alpha, 0.0001f)

        val lowerEnd = weekTitleVisual(isLowerTitle = true, fraction = 1f, reducedMotion = false)
        assertEquals(-ScheduleWeekMotionTokens.TitleRollFraction, lowerEnd.verticalFraction, 0.0001f)
        assertEquals(0f, lowerEnd.alpha, 0.0001f)

        val upperStart = weekTitleVisual(isLowerTitle = false, fraction = 0f, reducedMotion = false)
        assertEquals(ScheduleWeekMotionTokens.TitleRollFraction, upperStart.verticalFraction, 0.0001f)
        assertEquals(0f, upperStart.alpha, 0.0001f)

        val upperEnd = weekTitleVisual(isLowerTitle = false, fraction = 1f, reducedMotion = false)
        assertEquals(0f, upperEnd.verticalFraction, 0.0001f)
        assertEquals(1f, upperEnd.alpha, 0.0001f)

        // 滚轮只做单方向滚动：旧标题向上、新标题从下进，上下层位移支点错开，不致叠字。
        assertTrue(
            "旧标题应向上滚出",
            weekTitleVisual(true, 0.6f, reducedMotion = false).verticalFraction < 0f,
        )
        assertTrue(
            "新标题应从下滚入",
            weekTitleVisual(false, 0.6f, reducedMotion = false).verticalFraction > 0f,
        )
        // 减弱动画时不滚动，直接显示落位周标题。
        val reducedLower = weekTitleVisual(isLowerTitle = true, fraction = 0.4f, reducedMotion = true)
        assertEquals(0f, reducedLower.verticalFraction, 0.0001f)
        assertEquals(1f, reducedLower.alpha, 0.0001f)
        val reducedUpper = weekTitleVisual(isLowerTitle = false, fraction = 0.4f, reducedMotion = true)
        assertEquals(0f, reducedUpper.verticalFraction, 0.0001f)
        assertEquals(0f, reducedUpper.alpha, 0.0001f)
    }

    @Test
    fun `隐藏非本周开关默认显示且只收起非本周块`() {
        assertFalse(
            "默认必须显示非本周课程",
            UiPreferences.DEFAULT_HIDE_NON_CURRENT_WEEK,
        )
        assertTrue(courseBlockVisible(activeThisWeek = true, hideNonCurrentWeek = false))
        assertTrue(courseBlockVisible(activeThisWeek = false, hideNonCurrentWeek = false))
        assertTrue("开关打开后本周课仍要显示", courseBlockVisible(activeThisWeek = true, hideNonCurrentWeek = true))
        assertFalse("开关打开后非本周块收起", courseBlockVisible(activeThisWeek = false, hideNonCurrentWeek = true))
    }

    @Test
    fun `隐藏非本周开关按课块属性过滤且不影响本周课`() {
        // 第 1 周与第 10 周各有一门课，当前查看第 1 周：前者 active、后者是淡化块。
        val semester = SemesterSchedule(
            theorySchedule = listOf(
                course("本周课", day = 1, start = "1", end = "2", weeks = "1-16周"),
                course("稍后课", day = 3, start = "3", end = "4", weeks = "10-16周"),
            ),
        )
        val blocks = ScheduleGridPlanner.blocks(semester, week = 1, days = 7)
        assertEquals(2, blocks.size)
        val visibleDefault = blocks.filter { courseBlockVisible(it.active, hideNonCurrentWeek = false) }
        assertEquals("默认显示全部课块", 2, visibleDefault.size)
        val visibleHidden = blocks.filter { courseBlockVisible(it.active, hideNonCurrentWeek = true) }
        assertEquals("隐藏后只剩本周课块", 1, visibleHidden.size)
        assertEquals("本周课", visibleHidden.single().item.kcm)
        assertNotNull(blocks.firstOrNull { !it.active })
    }

    @Test
    fun `预览其他学期时隐藏今天标记与实时失败徽标`() {
        assertTrue(liveBadgesVisible(isPreviewingOtherTerm = false))
        assertFalse(liveBadgesVisible(isPreviewingOtherTerm = true))
    }

    @Test
    fun `回到本周仅在读学期且查看周不是本周时可见`() {
        assertTrue(
            "在读学期、查看第 7 周、本周是第 5 周：应显示",
            returnToCurrentWeekVisible(isPreviewingOtherTerm = false, week = 7, currentWeek = 5),
        )
        assertFalse(
            "已经在本周：不占位置",
            returnToCurrentWeekVisible(isPreviewingOtherTerm = false, week = 5, currentWeek = 5),
        )
        assertFalse(
            "预览其他学期：本周不适用，应隐藏",
            returnToCurrentWeekVisible(isPreviewingOtherTerm = true, week = 7, currentWeek = -1),
        )
        assertFalse(
            "预览其他学期即使传了本周周次也应隐藏",
            returnToCurrentWeekVisible(isPreviewingOtherTerm = true, week = 7, currentWeek = 5),
        )
    }

    @Test
    fun `周次索引覆盖 1 到 maxWeek 且标出本周与当前查看`() {
        val entries = weekPickerEntries(
            maxWeek = 18,
            viewingWeek = 7,
            currentWeek = 5,
            isPreviewingOtherTerm = false,
        )
        assertEquals("周次索引应覆盖 1..maxWeek", (1..18).toList(), entries.map { it.week })
        assertEquals("只有本周带本周徽标", listOf(5), entries.filter { it.isCurrentWeek }.map { it.week })
        assertEquals("只有查看周带当前查看徽标", listOf(7), entries.filter { it.isViewing }.map { it.week })

        // 查看周越界夹到范围内；maxWeek 至少 1 周。
        val clamped = weekPickerEntries(maxWeek = 18, viewingWeek = 99, currentWeek = -1, isPreviewingOtherTerm = true)
        assertEquals(18, clamped.last().week)
        assertTrue("预览其他学期不标本周", clamped.none { it.isCurrentWeek })
        assertEquals("查看周越界夹到末周", listOf(18), clamped.filter { it.isViewing }.map { it.week })
        assertEquals(1, weekPickerEntries(maxWeek = 0, viewingWeek = 1, currentWeek = -1, isPreviewingOtherTerm = true).size)
    }

    @Test
    fun `翻周 pager 灵敏度为 22% 阈值且单次最多翻一周`() {
        assertEquals(0.22f, ScheduleWeekMotionTokens.PagerSnapPositionalThreshold, 0.0001f)
        assertEquals(1, ScheduleWeekMotionTokens.PagerSnapDistanceAtMost)
        assertTrue(
            "阈值应低于 Compose 默认的 0.5",
            ScheduleWeekMotionTokens.PagerSnapPositionalThreshold < 0.5f,
        )
        assertEquals(0.85f, ScheduleWeekMotionTokens.PagerSnapDampingRatio, 0.0001f)
        assertEquals(700f, ScheduleWeekMotionTokens.PagerSnapStiffness, 0.0001f)
        assertEquals(4, WEEK_PICKER_COLUMNS)
        assertEquals("schedule.week-picker", SCHEDULE_WEEK_PICKER_OBJECT_ID)
    }

    @Test
    fun `切到课表首帧不预渲染相邻周，落位后再补`() {
        assertEquals(0, pagerBeyondViewportCount(warmed = false))
        assertEquals(1, pagerBeyondViewportCount(warmed = true))
        assertTrue("相邻周预热延迟应大于 0 且小于一帧感知上限", ScheduleWeekMotionTokens.AdjacentWarmDelayMs in 1..500)
    }

    @Test
    fun `页距计算区分落位页与相邻页且忽略 NaN 偏移`() {
        assertEquals(0f, pagerPageOffset(currentPage = 4, pageOffsetFraction = 0f, page = 4), 0.0001f)
        assertEquals(0.25f, pagerPageOffset(currentPage = 4, pageOffsetFraction = 0.25f, page = 4), 0.0001f)
        assertEquals(-0.75f, pagerPageOffset(currentPage = 4, pageOffsetFraction = 0.25f, page = 5), 0.0001f)
        assertEquals(-1.75f, pagerPageOffset(currentPage = 4, pageOffsetFraction = 0.25f, page = 6), 0.0001f)
        assertEquals(0f, pagerPageOffset(currentPage = 4, pageOffsetFraction = Float.NaN, page = 4), 0.0001f)
        // 景深按页距连续变化：落位 1.0，相邻 0.97，更远夹住不继续缩。
        val adjacent = pagerPageDepthScale(
            pagerPageOffset(currentPage = 4, pageOffsetFraction = 0f, page = 5),
            reducedMotion = false,
        )
        assertEquals(0.97f, adjacent, 0.0001f)
        assertEquals(
            "更远的页按 0.97 下限夹住，不继续缩小",
            0.97f,
            pagerPageDepthScale(
                pagerPageOffset(currentPage = 4, pageOffsetFraction = 0f, page = 6),
                reducedMotion = false,
            ),
            0.0001f,
        )
    }

    @Test
    fun `标题滚轮边界只在跨周或进出滚动时变化`() {
        val settled = weekTurnBoundary(position = 12f, minWeek = 1, maxWeek = 18)
        assertEquals(WeekTurnBoundary(lowerWeek = 12, upperWeek = 13, rolling = false), settled)

        // 拖动同一条页内的小幅偏移不改变边界，只改变进度。
        val midA = weekTurnBoundary(position = 12.2f, minWeek = 1, maxWeek = 18)
        val midB = weekTurnBoundary(position = 12.3f, minWeek = 1, maxWeek = 18)
        assertEquals(midA, midB)
        assertEquals(WeekTurnBoundary(lowerWeek = 12, upperWeek = 13, rolling = true), midA)
        assertEquals(0.2f, weekTurnFraction(12.2f, minWeek = 1, maxWeek = 18), 0.0001f)
        assertEquals(0.3f, weekTurnFraction(12.3f, minWeek = 1, maxWeek = 18), 0.0001f)

        // 跨过整周边界后边界才换到下一组。
        val crossed = weekTurnBoundary(position = 13f, minWeek = 1, maxWeek = 18)
        assertEquals(WeekTurnBoundary(lowerWeek = 13, upperWeek = 14, rolling = false), crossed)

        // 反向拖动：低周回到 12，高周 13，进度 0.8。
        val back = weekTurnBoundary(position = 12.8f, minWeek = 1, maxWeek = 18)
        assertEquals(WeekTurnBoundary(lowerWeek = 12, upperWeek = 13, rolling = true), back)
        assertEquals(0.8f, weekTurnFraction(12.8f, minWeek = 1, maxWeek = 18), 0.0001f)

        // 末周不能滚到不存在的下一周。
        val last = weekTurnBoundary(position = 18f, minWeek = 1, maxWeek = 18)
        assertEquals(WeekTurnBoundary(lowerWeek = 18, upperWeek = 18, rolling = false), last)
    }

    @Test
    fun `每页周一日期按自身周次算与锚点平移等价（1 到 20 周）`() {
        val today = LocalDate.of(2026, 12, 3)
        val todayIndex = 4
        val currentWeek = 12
        for (viewedWeek in 1..20) {
            val anchor = weekMonday(today, todayIndex, currentWeek, viewedWeek)
            for (pageWeek in 1..20) {
                assertEquals(
                    "查看第 $viewedWeek 周时第 $pageWeek 页的周一应与锚点平移一致",
                    anchor.plusWeeks((pageWeek - viewedWeek).toLong()),
                    weekMonday(today, todayIndex, currentWeek, pageWeek),
                )
            }
        }
        // 跨年边界：第 1 周或更早的页面落回上一年也不出错。
        assertEquals(
            LocalDate.of(2025, 12, 29),
            weekMonday(LocalDate.of(2026, 1, 7), todayIndex = 3, currentWeek = 2, displayWeek = 1),
        )
    }

    @Test
    fun `整学期布置计划按周复用同一份课块并只解析一次`() {
        val semester = SemesterSchedule(
            theorySchedule = listOf(
                course("本周课", day = 1, start = "1", end = "2", weeks = "1-16周"),
                course("稍后课", day = 3, start = "3", end = "4", weeks = "10-16周"),
            ),
        )
        val plan = ScheduleGridPlanner.plan(semester, days = 7)
        val week1 = plan.blocks(1)
        val week10 = plan.blocks(10)
        assertEquals(week1, ScheduleGridPlanner.blocks(semester, week = 1, days = 7))
        assertEquals(week10, ScheduleGridPlanner.blocks(semester, week = 10, days = 7))
        // 同一周的多次调用复用同一列表实例，页重组不重新分配。
        assertSame("同一周应复用同一份课块", week1, plan.blocks(1))
        assertSame(week10, plan.blocks(10))
        assertTrue(ScheduleGridPlanner.plan(null).blocks(1).isEmpty())
    }

    @Test
    fun `淡化色槽与整块半透明叠在格子底上等价`() {
        val tone = AppColors.CourseTones.tones.first()
        val base = AppColors.Cell
        val tone0 = tone
        val faded = fadeCourseTone(tone0, base, alpha = 0.45f)
        fun blend(c: androidx.compose.ui.graphics.Color): androidx.compose.ui.graphics.Color =
            androidx.compose.ui.graphics.Color(
                red = c.red * 0.45f + base.red * 0.55f,
                green = c.green * 0.45f + base.green * 0.55f,
                blue = c.blue * 0.45f + base.blue * 0.55f,
                alpha = 1f,
            )
        assertEquals(blend(tone0.background), faded.background)
        assertEquals(blend(tone0.ink), faded.ink)
        assertEquals(blend(tone0.footer), faded.footer)
        assertEquals(blend(tone0.border), faded.border)
        assertEquals(1f, faded.background.alpha, 0.0001f)
        // 透明度夹到 0..1：1 时就是原色槽，0 时就是格子底。
        assertEquals(tone0.background, fadeCourseTone(tone0, base, alpha = 1f).background)
        assertEquals(base, fadeCourseTone(tone0, base, alpha = 0f).background)
    }

    @Test
    fun `下一条失败到期边界只取未过期且非手动测试的记录`() {
        val now = 1_000L
        val open = signFailure("a", expiresAt = 5_000L)
        val later = signFailure("b", expiresAt = 9_000L)
        val expired = signFailure("c", expiresAt = 500L)
        assertEquals(5_000L, nextSignFailureExpiry(listOf(later, open, expired), now))
        assertEquals(null, nextSignFailureExpiry(listOf(expired), now))
        assertEquals(null, nextSignFailureExpiry(emptyList(), now))
    }

    private fun signFailure(id: String, expiresAt: Long) = edu.swun.aci.signer.SignFailure(
        activityId = id,
        courseName = "测试课",
        roomName = "BX-202",
        courseTime = "08:30-10:05",
        occurredAtEpochMillis = 100L,
        expiresAtEpochMillis = expiresAt,
        reason = edu.swun.aci.signer.SignFailureReason.OUT_OF_SCOPE,
    )
}
