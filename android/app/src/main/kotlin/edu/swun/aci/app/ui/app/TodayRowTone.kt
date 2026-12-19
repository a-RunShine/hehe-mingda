package edu.swun.aci.app.ui.app

import androidx.compose.ui.graphics.Color

/**
 * 今日课表的三态（#311 颜色修订二）。
 *
 * 状态判断从 `TodayRow` 里抽出来，边界是闭区间：正好到开始时刻算「进行中」，
 * 正好到结束时刻算「已上」。原来这段 `when` 写在组合函数里，边界只能靠读代码确认。
 */
internal enum class TodayCourseState(val label: String) {
    DONE("已上"),
    LIVE("进行中"),
    UPCOMING("待上"),
}

/**
 * 一行今日课表的五个颜色槽位。[node] 为 null 表示空心节点（未开始）。
 */
internal data class TodayRowTone(
    val node: Color?,
    val dot: Color,
    val text: Color,
    val border: Color,
    val title: Color,
)

internal fun todayCourseState(nowSec: Int, startSec: Int, endSec: Int): TodayCourseState = when {
    nowSec >= endSec -> TodayCourseState.DONE
    nowSec >= startSec -> TodayCourseState.LIVE
    else -> TodayCourseState.UPCOMING
}

/**
 * 状态 → 颜色的唯一一张表。
 *
 * 原来同一个状态字符串在 `TodayRow` 里被五个地方各判一次（节点、圆点、文字、描边、
 * 课程名），新增一个状态要改五处；现在只改这里。色彩语义：
 * - 已上 / 待上：文字用中性灰，只有圆点带状态色（`DESIGN_STANDARDS` 第 3 条）；
 * - 进行中：整行用「当前时段」品牌红 [AppPalette.now] / [AppPalette.nowInk]，
 *   不再用状态蓝 `live` —— 蓝仍是「可签窗口内」的状态色。
 */
internal fun todayRowTone(state: TodayCourseState, p: AppPalette): TodayRowTone = when (state) {
    TodayCourseState.DONE -> TodayRowTone(
        node = p.status.ok,
        dot = p.status.ok,
        text = p.surface.ink3,
        border = p.surface.cardLine,
        title = p.surface.ink2,
    )

    TodayCourseState.LIVE -> TodayRowTone(
        node = p.now,
        dot = p.now,
        text = p.nowInk,
        border = p.now,
        title = p.surface.ink,
    )

    TodayCourseState.UPCOMING -> TodayRowTone(
        node = null,
        dot = p.surface.ink3,
        text = p.surface.ink3,
        border = p.surface.cardLine,
        title = p.surface.ink,
    )
}
