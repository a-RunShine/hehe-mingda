package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 课表切周动效纯逻辑：方向判定、边界拦截、手势阈值、拖动预览、错峰偏移与减弱动画降级。
 */
class ScheduleWeekMotionTest {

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
    fun `边界周拦截不越界`() {
        val first = weekStepTarget(currentWeek = 1, delta = -1, maxWeek = 18)
        assertNull(first.targetWeek)
        assertTrue(first.blockedAtBoundary)

        val last = weekStepTarget(currentWeek = 18, delta = 1, maxWeek = 18)
        assertNull(last.targetWeek)
        assertTrue(last.blockedAtBoundary)

        val middleNext = weekStepTarget(currentWeek = 5, delta = 1, maxWeek = 18)
        assertEquals(6, middleNext.targetWeek)
        assertFalse(middleNext.blockedAtBoundary)

        val middlePrev = weekStepTarget(currentWeek = 5, delta = -1, maxWeek = 18)
        assertEquals(4, middlePrev.targetWeek)
        assertFalse(middlePrev.blockedAtBoundary)
    }

    @Test
    fun `只有一周时两个方向都被拦截且零步进不算撞边界`() {
        assertTrue(weekStepTarget(currentWeek = 1, delta = -1, maxWeek = 1).blockedAtBoundary)
        assertTrue(weekStepTarget(currentWeek = 1, delta = 1, maxWeek = 1).blockedAtBoundary)
        val zero = weekStepTarget(currentWeek = 3, delta = 0, maxWeek = 10)
        assertNull(zero.targetWeek)
        assertFalse(zero.blockedAtBoundary)
    }

    @Test
    fun `大步跨界时夹到边界而不是越界`() {
        assertEquals(20, weekStepTarget(currentWeek = 18, delta = 5, maxWeek = 20).targetWeek)
        assertEquals(1, weekStepTarget(currentWeek = 3, delta = -5, maxWeek = 20).targetWeek)
    }

    @Test
    fun `手势方向按 40dp 阈值与密度换算`() {
        val density = 2f
        // 40dp * 2 = 80px
        assertEquals(1, weekSwipeDirection(-80.1f, density))
        assertEquals(-1, weekSwipeDirection(80.1f, density))
        assertEquals(0, weekSwipeDirection(-79.9f, density))
        assertEquals(0, weekSwipeDirection(79.9f, density))
        assertEquals(0, weekSwipeDirection(0f, density))
        assertEquals(0, weekSwipeDirection(-500f, density = 0f))
        // 刚好到阈值也触发，阈值边界稳定。
        assertEquals(1, weekSwipeDirection(-80f, density))
        assertEquals(-1, weekSwipeDirection(80f, density))
    }

    @Test
    fun `手势松手目标受阈值与边界双重约束`() {
        val density = 2f
        // 未过阈值：空目标且不算撞边界。
        val tooShort = weekSwipeTarget(5, totalDragPx = -30f, density = density, maxWeek = 18)
        assertNull(tooShort.targetWeek)
        assertFalse(tooShort.blockedAtBoundary)

        // 左滑下一周。
        val next = weekSwipeTarget(5, totalDragPx = -120f, density = density, maxWeek = 18)
        assertEquals(6, next.targetWeek)
        assertFalse(next.blockedAtBoundary)

        // 右滑上一周。
        val prev = weekSwipeTarget(5, totalDragPx = 120f, density = density, maxWeek = 18)
        assertEquals(4, prev.targetWeek)

        // 末周继续左滑：拦截。
        val edgeLast = weekSwipeTarget(18, totalDragPx = -200f, density = density, maxWeek = 18)
        assertNull(edgeLast.targetWeek)
        assertTrue(edgeLast.blockedAtBoundary)

        // 第 1 周继续右滑：拦截。
        val edgeFirst = weekSwipeTarget(1, totalDragPx = 200f, density = density, maxWeek = 18)
        assertNull(edgeFirst.targetWeek)
        assertTrue(edgeFirst.blockedAtBoundary)
    }

    @Test
    fun `拖动跟手预览左滑增加周位置右滑减少并夹在范围内`() {
        val width = 1000f
        val density = 2f
        val forward = weekDragPreview(
            anchorPosition = 5f,
            rawDragPx = -100f,
            density = density,
            viewportWidthPx = width,
            maxWeek = 18,
        )
        assertTrue("左滑应朝下一周推进", forward.position > 5f)
        assertTrue("跟手应带阻力，不到一整周", forward.position < 5.5f)
        assertEquals(0f, forward.edgeBouncePx, 0.0001f)

        val backward = weekDragPreview(
            anchorPosition = 5f,
            rawDragPx = 100f,
            density = density,
            viewportWidthPx = width,
            maxWeek = 18,
        )
        assertTrue("右滑应朝上一周回退", backward.position < 5f)
        assertEquals(0f, backward.edgeBouncePx, 0.0001f)

        // 一次超长拖动也不会越过首尾周，也不会一次跨过多个周次。
        val clampedLast = weekDragPreview(17.8f, -5000f, density, width, maxWeek = 18)
        assertEquals(18f, clampedLast.position, 0.0001f)
        val clampedFirst = weekDragPreview(1.2f, 5000f, density, width, maxWeek = 18)
        assertEquals(1f, clampedFirst.position, 0.0001f)
        val oneStep = weekDragPreview(5f, -5000f, density, width, maxWeek = 18)
        assertEquals(6f, oneStep.position, 0.0001f)
        val oneStepBack = weekDragPreview(5f, 5000f, density, width, maxWeek = 18)
        assertEquals(4f, oneStepBack.position, 0.0001f)
    }

    @Test
    fun `边界周拖动不越界只给受限橡皮筋回弹`() {
        val density = 2f
        val atFirst = weekDragPreview(
            anchorPosition = 1f,
            rawDragPx = 1000f,
            density = density,
            viewportWidthPx = 1000f,
            maxWeek = 18,
        )
        assertEquals(1f, atFirst.position, 0.0001f)
        assertTrue("第 1 周右拖应出现正向回弹位移", atFirst.edgeBouncePx > 0f)
        assertEquals(
            "回弹位移不超过 10dp",
            ScheduleWeekMotionTokens.BoundaryBounceDp * density,
            atFirst.edgeBouncePx,
            0.0001f,
        )

        val atLast = weekDragPreview(
            anchorPosition = 18f,
            rawDragPx = -1000f,
            density = density,
            viewportWidthPx = 1000f,
            maxWeek = 18,
        )
        assertEquals(18f, atLast.position, 0.0001f)
        assertTrue("末周左拖应出现负向回弹位移", atLast.edgeBouncePx < 0f)
        assertEquals(
            -ScheduleWeekMotionTokens.BoundaryBounceDp * density,
            atLast.edgeBouncePx,
            0.0001f,
        )

        // 非法视口 / 密度 / NaN 输入不产生越界或 NaN。
        val invalid = weekDragPreview(5f, -100f, density = 0f, viewportWidthPx = 1000f, maxWeek = 18)
        assertEquals(5f, invalid.position, 0.0001f)
        assertEquals(0f, invalid.edgeBouncePx, 0.0001f)
        val nan = weekDragPreview(5f, Float.NaN, density, 1000f, maxWeek = 18)
        assertEquals(5f, nan.position, 0.0001f)
        assertEquals(0f, nan.edgeBouncePx, 0.0001f)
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
    fun `旧周向左微缩淡出新周从右滑入`() {
        val outgoing = weekPageVisual(isLowerPage = true, fraction = 1f, reducedMotion = false)
        assertEquals(-ScheduleWeekMotionTokens.OutgoingSlideFraction, outgoing.translationFraction, 0.0001f)
        assertEquals(0.96f, outgoing.scale, 0.0001f)
        assertEquals(0f, outgoing.alpha, 0.0001f)

        val outgoingStart = weekPageVisual(isLowerPage = true, fraction = 0f, reducedMotion = false)
        assertEquals(0f, outgoingStart.translationFraction, 0.0001f)
        assertEquals(1f, outgoingStart.scale, 0.0001f)
        assertEquals(1f, outgoingStart.alpha, 0.0001f)

        val incomingStart = weekPageVisual(isLowerPage = false, fraction = 0f, reducedMotion = false)
        assertEquals(ScheduleWeekMotionTokens.IncomingSlideFraction, incomingStart.translationFraction, 0.0001f)
        assertEquals(ScheduleWeekMotionTokens.IncomingScaleStart, incomingStart.scale, 0.0001f)
        assertEquals(0f, incomingStart.alpha, 0.0001f)

        val incomingEnd = weekPageVisual(isLowerPage = false, fraction = 1f, reducedMotion = false)
        assertEquals(0f, incomingEnd.translationFraction, 0.0001f)
        assertEquals(1f, incomingEnd.scale, 0.0001f)
        assertEquals(1f, incomingEnd.alpha, 0.0001f)
    }

    @Test
    fun `旧周逐步淡出新周逐步显亮且进度越界被夹住`() {
        var previousLower = 1f
        var previousUpper = 0f
        for (f in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val lower = weekPageVisual(isLowerPage = true, fraction = f, reducedMotion = false)
            val upper = weekPageVisual(isLowerPage = false, fraction = f, reducedMotion = false)
            assertTrue("旧周透明度应单调递减", lower.alpha <= previousLower)
            assertTrue("新周透明度应单调递增", upper.alpha >= previousUpper)
            assertTrue(lower.alpha in 0f..1f)
            assertTrue(upper.alpha in 0f..1f)
            previousLower = lower.alpha
            previousUpper = upper.alpha
        }
        val over = weekPageVisual(isLowerPage = true, fraction = 3f, reducedMotion = false)
        assertEquals(0f, over.alpha, 0.0001f)
        assertEquals(0.96f, over.scale, 0.0001f)
        val under = weekPageVisual(isLowerPage = false, fraction = -2f, reducedMotion = false)
        assertEquals(0f, under.alpha, 0.0001f)
    }

    @Test
    fun `减弱动画时翻页退化为瞬间直切`() {
        val lower = weekPageVisual(isLowerPage = true, fraction = 0.5f, reducedMotion = true)
        assertEquals(0f, lower.translationFraction, 0.0001f)
        assertEquals(1f, lower.scale, 0.0001f)
        assertEquals(1f, lower.alpha, 0.0001f)

        val upper = weekPageVisual(isLowerPage = false, fraction = 0.5f, reducedMotion = true)
        assertEquals(0f, upper.translationFraction, 0.0001f)
        assertEquals(1f, upper.scale, 0.0001f)
        assertEquals(0f, upper.alpha, 0.0001f)
    }

    @Test
    fun `周次标题上下滚轮与翻页同步且减弱动画直切`() {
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

        val reducedLower = weekTitleVisual(isLowerTitle = true, fraction = 0.4f, reducedMotion = true)
        assertEquals(0f, reducedLower.verticalFraction, 0.0001f)
        assertEquals(1f, reducedLower.alpha, 0.0001f)
        val reducedUpper = weekTitleVisual(isLowerTitle = false, fraction = 0.4f, reducedMotion = true)
        assertEquals(0f, reducedUpper.verticalFraction, 0.0001f)
        assertEquals(0f, reducedUpper.alpha, 0.0001f)
    }

    @Test
    fun `每列错峰 12 到 16 毫秒且总时长落在 220 到 260 毫秒`() {
        assertEquals(14, ScheduleWeekMotionTokens.CardStaggerPerColumnMs)
        assertTrue(ScheduleWeekMotionTokens.CardStaggerPerColumnMs in 12..16)
        assertTrue(
            "错峰总时长 ${ScheduleWeekMotionTokens.CardStaggerTotalMs} 应在 220–260ms",
            ScheduleWeekMotionTokens.CardStaggerTotalMs in 220..260,
        )

        val delays = (1..7).map { weekCardStaggerDelayMs(it, reducedMotion = false) }
        assertEquals(listOf(0, 14, 28, 42, 56, 70, 84), delays)
        // 列号越界被夹住，不产生负延迟或越界延迟。
        assertEquals(0, weekCardStaggerDelayMs(0, reducedMotion = false))
        assertEquals(84, weekCardStaggerDelayMs(8, reducedMotion = false))
        // 减弱动画没有错峰。
        assertEquals(0, weekCardStaggerDelayMs(7, reducedMotion = true))
    }

    @Test
    fun `课程卡片浮现进度按列递增且在整页落位时全部完成`() {
        // 同一可视进度下，越靠后的列浮现越少（轻错峰）。
        val visibility = 0.35f
        val progress = (1..7).map { weekCardRevealProgress(visibility, it, reducedMotion = false) }
        for (i in 1 until progress.size) {
            assertTrue(
                "第 ${i + 1} 列进度应不高于第 $i 列：$progress",
                progress[i] <= progress[i - 1],
            )
        }
        // 刚开始时第一列也还没浮出来。
        assertEquals(0f, weekCardRevealProgress(0f, 1, reducedMotion = false), 0.0001f)
        // 整页落位（visibility = 1）时所有列包括最晚的第 7 列都完整显示。
        for (column in 1..7) {
            assertEquals(
                "第 $column 列在落位时应完整显示",
                1f,
                weekCardRevealProgress(1f, column, reducedMotion = false),
                0.0001f,
            )
        }
        // 越界进度夹住，不产生负值或大于 1 的值。
        assertEquals(0f, weekCardRevealProgress(-1f, 1, reducedMotion = false), 0.0001f)
        assertEquals(1f, weekCardRevealProgress(4f, 7, reducedMotion = false), 0.0001f)
        // 减弱动画直接瞬间显示，不等待错峰。
        for (column in 1..7) {
            assertEquals(1f, weekCardRevealProgress(0f, column, reducedMotion = true), 0.0001f)
        }
    }

    @Test
    fun `单列浮现完成时间点不晚于整页落位`() {
        var lastColumnDone = 0f
        for (step in 1..240) {
            val visibility = step / 240f
            if (weekCardRevealProgress(visibility, 7, reducedMotion = false) >= 1f) {
                lastColumnDone = step.toFloat()
                break
            }
        }
        assertEquals(234f, lastColumnDone, 0.0001f)
        assertTrue(lastColumnDone <= ScheduleWeekMotionTokens.TurnDurationMs)
    }

    @Test
    fun `周次步进结果始终在有效范围内`() {
        for (week in 1..18) {
            for (delta in listOf(-1, 1)) {
                val result = weekStepTarget(week, delta, maxWeek = 18)
                val target = result.targetWeek
                if (target != null) {
                    assertNotNull(target)
                    assertTrue(target in 1..18)
                } else {
                    assertTrue(result.blockedAtBoundary)
                }
            }
        }
    }
}
