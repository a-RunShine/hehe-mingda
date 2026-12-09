package edu.swun.aci.signer

/**
 * 洞察卡的**出场时序契约**：把 `prototype-0.1.0` 标签里的原型 insight.html（v1.15.7）里
 * 每张卡的元素动画延时/时长搬成纯数据，界面照这张表播，单测照这张表钉。
 *
 * 为什么要单独成表：动画「看着差不多」是最容易悄悄漂的东西 —— 有人把图例的
 * 200ms 错峰删了，卡还是能显示，只是从「逐行浮现」变成「一起蹦出来」，
 * 没有任何编译错误或行为断言会红。把延时写成数据，漂移才能在 JVM 单测里被抓到。
 *
 * 数值出处（insight.html 的 CSS 关键帧与内联 --d 变量）：
 *  - .fxline 0.36s / delay .06s（L132–133）；.fxg .stat 0.42s，延时 .18/.30/.42（L134–137）
 *  - 学费卡 .thd 0s / .tsub .10s / .tnote 1.16s / .ttail 第 1、2 行 .63/.71s（L147–153）
 *  - 时段卡图例 L0=200ms、每行 +70ms（L919–920、932–934），两行统计 .80/.88（L161–163），
 *    顶部两枚胶囊 1.45/1.53（L165–167）
 *  - 类型卡图例 --d:200ms（L954），「专业课 vs 水课」.92s（L169–170），含金量 1.58s（L171–172）
 *  - 周度密度柱 i*55ms（L994）；坐牢日历 i*45ms（L1038）；空闲时间轴 (d-1)*70ms（L1072）
 *  - 进度环/环图 1.15s（L199、834–841），横条 0.95s（L184–198）
 */
object InsightMotion {

    /** 卡片顺序（原型 INSIGHT_CARDS 的 key，index.html L1617–1626）。 */
    val CARD_KEYS: List<String> = listOf(
        "semester", "tuition", "period", "type", "density", "health", "prison", "free",
    )

    /** 卡片标题，与 CARD_KEYS 一一对应（原型 INSIGHT_CARDS[].t）。 */
    val CARD_TITLES: List<String> = listOf(
        "学期进度追踪", "学费换算", "时段分布画像", "课程类型画像",
        "周度密度", "作息健康指数", "课程坐牢指数", "空闲时间块分析",
    )

    /** 一个元素的出场节拍：延时 + 时长（毫秒）。 */
    data class Beat(val delayMs: Int, val durationMs: Int) {
        /** 这个元素完全显形所需的绝对时刻。 */
        val endMs: Int get() = delayMs + durationMs
    }

    const val RING_MS = 1150
    const val BAR_MS = 950
    const val ARC_MS = 1150

    // ---- 1 学期进度 ----
    val semesterLine = Beat(60, 360)
    val semesterStats = listOf(Beat(180, 420), Beat(300, 420), Beat(420, 420))

    // ---- 2 学费换算 ----
    val tuitionTitle = Beat(0, 360)
    val tuitionSubtitle = Beat(100, 340)
    val tuitionBurned = Beat(1160, 340)
    val tuitionTail = listOf(Beat(630, 340), Beat(710, 340))
    val tuitionBarStart = Beat(1050, BAR_MS)

    /**
     * 每日价值行。原型文字延时是 `--d + 40ms`（`.tsq`），`--d` 本身是 220+70i。
     * 条子时长是 0.9s，从 1050+70i 起跑。
     */
    fun tuitionRow(index: Int): Pair<Beat, Beat> =
        Beat(260 + index * 70, 340) to Beat(1050 + index * 70, 900)

    // ---- 3 时段分布 ----
    val periodDonut = Beat(0, ARC_MS)
    fun periodLegendRow(index: Int): Beat = Beat(200 + index * 70, 400)
    val periodStats = listOf(Beat(800, 420), Beat(880, 420))
    val periodPills = listOf(Beat(1450, 420), Beat(1530, 420))

    // ---- 4 课程类型 ----
    val typeDonuts = Beat(0, ARC_MS)
    fun typeLegendRow(index: Int): Beat = Beat(200, 400)
    val typeCompareLine = Beat(920, 400)
    val typeGradBar = Beat(1000, BAR_MS)
    val typeGradLine = Beat(1060, 360)
    val typeGold = Beat(1580, 420)

    // ---- 5 周度密度 ----
    fun densityBar(index: Int): Beat = Beat(index * 55, 850)

    // ---- 6 作息健康 ----
    val healthRing = Beat(0, RING_MS)

    // ---- 7 坐牢 ----
    fun prisonCalendarCell(index: Int): Beat = Beat(index * 45, 460)

    // ---- 8 空闲块 ----
    fun freeTimelineRow(dayIndex: Int): Beat = Beat(dayIndex * 70, 850)

    /** 整卡动画总时长（取该卡所有节拍的最后一个终点）。 */
    fun totalMs(beats: List<Beat>): Int = beats.maxOfOrNull { it.endMs } ?: 0
}
