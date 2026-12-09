package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 出场时序契约（InsightMotion）与卡片顺序的守门。
 *
 * `prototype-0.1.0` 标签里原型 insight.html v1.15.7 的动画是「每张卡按元素逐层浮现」，
 * 这些延时**不是装饰**：时段卡的图例要等环开始画 0.2s 后才逐行出来，
 * 学费卡的条子要等文字全显完才起跑。把它们写成数据后，改动要么在这里被钉住，
 * 要么在 InsightEngineTest 之外没有任何东西会红。
 */
class InsightMotionTest {

    @Test
    @DisplayName("卡片顺序与原型 INSIGHT_CARDS 一致（八张，一卡一名）")
    fun cardOrderMatchesPrototype() {
        assertEquals(8, InsightMotion.CARD_KEYS.size)
        assertEquals(8, InsightMotion.CARD_TITLES.size)
        assertEquals(
            listOf("semester", "tuition", "period", "type", "density", "health", "prison", "free"),
            InsightMotion.CARD_KEYS,
        )
        assertEquals("学期进度追踪", InsightMotion.CARD_TITLES[0])
        assertEquals("课程类型画像", InsightMotion.CARD_TITLES[3])
        assertEquals("空闲时间块分析", InsightMotion.CARD_TITLES[7])
    }

    @Test
    @DisplayName("学期卡：进度条下的小字先出，三行统计自上而下 0.18/0.30/0.42s")
    fun semesterBeats() {
        assertEquals(60, InsightMotion.semesterLine.delayMs)
        assertEquals(listOf(180, 300, 420), InsightMotion.semesterStats.map { it.delayMs })
        // 三行是**错峰重叠**（后一行在前一行收尾之前就起跑），这是原型的观感，不是 bug：
        // 只要延时严格递增，视觉上就是自上而下一个接一个浮上来。
        assertTrue(InsightMotion.semesterStats[0].delayMs < InsightMotion.semesterStats[1].delayMs)
        assertTrue(InsightMotion.semesterStats[1].delayMs < InsightMotion.semesterStats[2].delayMs)
    }

    @Test
    @DisplayName("学费卡：文字自上而下先出，条子等文字显完才起跑（1050ms）")
    fun tuitionBeats() {
        assertEquals(0, InsightMotion.tuitionTitle.delayMs)
        assertEquals(100, InsightMotion.tuitionSubtitle.delayMs)
        assertEquals(1160, InsightMotion.tuitionBurned.delayMs)
        assertEquals(1050, InsightMotion.tuitionBarStart.delayMs)
        val (text0, bar0) = InsightMotion.tuitionRow(0)
        val (text1, bar1) = InsightMotion.tuitionRow(1)
        assertEquals(260, text0.delayMs)
        assertEquals(330, text1.delayMs)
        assertEquals(900, bar0.durationMs)
        assertEquals(1050, bar0.delayMs)
        assertEquals(1120, bar1.delayMs)
        assertTrue(text0.endMs < bar0.delayMs, "第一行文字必须先显完，条子才起跑")
    }

    @Test
    @DisplayName("时段卡：环先画，0.2s 后图例每行 +70ms；两行统计再往后接")
    fun periodBeats() {
        assertEquals(0, InsightMotion.periodDonut.delayMs)
        assertEquals(listOf(200, 270, 340), (0..2).map { InsightMotion.periodLegendRow(it).delayMs })
        assertEquals(listOf(800, 880), InsightMotion.periodStats.map { it.delayMs })
        assertEquals(listOf(1450, 1530), InsightMotion.periodPills.map { it.delayMs })
        assertTrue(
            InsightMotion.periodLegendRow(2).endMs <= InsightMotion.periodStats[0].delayMs,
            "图例第三行显完才轮到统计行",
        )
    }

    @Test
    @DisplayName("类型卡（v1.15.7）：图例 0.2s、专业课 vs 水课 0.92s、含金量 1.58s")
    fun typeBeats() {
        assertEquals(200, InsightMotion.typeLegendRow(0).delayMs)
        assertEquals(920, InsightMotion.typeCompareLine.delayMs)
        assertEquals(1000, InsightMotion.typeGradBar.delayMs)
        assertEquals(1060, InsightMotion.typeGradLine.delayMs)
        assertEquals(1580, InsightMotion.typeGold.delayMs)
        assertTrue(InsightMotion.typeGradLine.endMs <= InsightMotion.typeGold.delayMs)
    }

    @Test
    @DisplayName("周度密度 / 坐牢 / 空闲的错峰步长：55ms / 45ms / 70ms")
    fun staggerSteps() {
        assertEquals(listOf(0, 55, 110), (0..2).map { InsightMotion.densityBar(it).delayMs })
        assertEquals(listOf(0, 45, 90), (0..2).map { InsightMotion.prisonCalendarCell(it).delayMs })
        assertEquals(listOf(0, 70, 140), (0..2).map { InsightMotion.freeTimelineRow(it).delayMs })
    }

    @Test
    @DisplayName("环图与横条时长：环 1.15s、条 0.95s（原型 ring / hb 动画）")
    fun durations() {
        assertEquals(1150, InsightMotion.RING_MS)
        assertEquals(950, InsightMotion.BAR_MS)
        assertEquals(1150, InsightMotion.ARC_MS)
        assertEquals(1150, InsightMotion.healthRing.durationMs)
        assertEquals(950, InsightMotion.tuitionBarStart.durationMs)
        assertEquals(1000 + 950, InsightMotion.typeGradBar.endMs)
    }

    @Test
    @DisplayName("整卡总时长单调：类型卡比时段卡晚收尾（含金量 1.58s 是最后一项）")
    fun totalDurationOrdering() {
        val period = InsightMotion.totalMs(
            listOf(InsightMotion.periodDonut) + (0..2).map { InsightMotion.periodLegendRow(it) } +
                InsightMotion.periodStats + InsightMotion.periodPills,
        )
        val type = InsightMotion.totalMs(
            listOf(InsightMotion.typeDonuts, InsightMotion.typeCompareLine, InsightMotion.typeGradBar,
                InsightMotion.typeGradLine, InsightMotion.typeGold),
        )
        assertEquals(1530 + 420, period)
        assertEquals(1580 + 420, type)
        assertTrue(type > period)
    }
}
