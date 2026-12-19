package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 今日课表的状态与配色表（#311 颜色修订二）。
 *
 * 只断言投影出口：三个状态的五个颜色槽位，以及状态边界的开闭。
 * 这些判断原来散在 `TodayRow` 的五个 `when` 里，只能靠读源码确认。
 *
 * 红证明：把「进行中」的 `p.now` / `p.nowInk` 改回 `p.status.live` / `p.status.liveInk`，
 * 末两条断言直接失败；源码守门另有一条规则盯住同一个退化。
 */
class TodayRowToneTest {

    private val palettes = listOf("浅色" to Palettes.Light, "深色" to Palettes.Dark)

    @Test
    fun `正好到开始时刻算进行中`() {
        assertEquals(
            TodayCourseState.LIVE,
            todayCourseState(nowSec = 100, startSec = 100, endSec = 200),
        )
    }

    @Test
    fun `正好到结束时刻算已上`() {
        assertEquals(
            TodayCourseState.DONE,
            todayCourseState(nowSec = 200, startSec = 100, endSec = 200),
        )
    }

    @Test
    fun `还没到开始时刻算待上`() {
        assertEquals(
            TodayCourseState.UPCOMING,
            todayCourseState(nowSec = 99, startSec = 100, endSec = 200),
        )
    }

    @Test
    fun `已上只有圆点带状态色`() {
        for ((name, p) in palettes) {
            val tone = todayRowTone(TodayCourseState.DONE, p)
            assertEquals(name, p.status.ok, tone.node)
            assertEquals(name, p.status.ok, tone.dot)
            assertEquals(name, p.surface.ink3, tone.text)
            assertEquals(name, p.surface.cardLine, tone.border)
            assertEquals(name, p.surface.ink2, tone.title)
        }
    }

    @Test
    fun `待上是空心节点且文字中性`() {
        for ((name, p) in palettes) {
            val tone = todayRowTone(TodayCourseState.UPCOMING, p)
            assertNull(name, tone.node)
            assertEquals(name, p.surface.ink3, tone.dot)
            assertEquals(name, p.surface.ink3, tone.text)
            assertEquals(name, p.surface.cardLine, tone.border)
            assertEquals(name, p.surface.ink, tone.title)
        }
    }

    @Test
    fun `进行中整行用当前时段品牌红而不是状态蓝`() {
        for ((name, p) in palettes) {
            val tone = todayRowTone(TodayCourseState.LIVE, p)
            assertEquals(name, p.now, tone.node)
            assertEquals(name, p.now, tone.dot)
            assertEquals(name, p.nowInk, tone.text)
            assertEquals(name, p.now, tone.border)
            assertEquals(name, p.surface.ink, tone.title)
            assertNotEquals(name, p.status.live, tone.dot)
            assertNotEquals(name, p.status.liveInk, tone.text)
        }
    }
}
