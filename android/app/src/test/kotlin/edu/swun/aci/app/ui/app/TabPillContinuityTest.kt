package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TabPillContinuityTest {
    @Test
    fun `切换前景层不改变可见颜色混合且三层快速切换不会闪底`() {
        val weights = mapOf(MainTab.HOME to .51f, MainTab.SCHEDULE to .18f, MainTab.ME to .31f)
        val shade = mapOf(MainTab.HOME to .2f, MainTab.SCHEDULE to .65f, MainTab.ME to 1f)
        val expected = MainTab.entries.sumOf { ((weights.getValue(it) * shade.getValue(it)).toDouble()) }.toFloat()
        for (selected in MainTab.entries) {
            val layers = MainTab.entries.filter { it != selected } + selected
            var pixel = 0f
            for (layer in layers) {
                val alpha = tabCompositeAlpha(layer, selected, weights::getValue)
                pixel = shade.getValue(layer) * alpha + pixel * (1f - alpha)
            }
            assertEquals("换了命中目标不该让同一帧突然变色", expected, pixel, .0001f)
        }
        val single: (MainTab) -> Float = { if (it == MainTab.HOME) 1f else 0f }
        assertEquals(1f, tabCompositeAlpha(MainTab.HOME, MainTab.SCHEDULE, single), 0f)
        assertEquals(0f, tabCompositeAlpha(MainTab.SCHEDULE, MainTab.SCHEDULE, single), 0f)
    }

    @Test
    fun `相同滑动速度不受事件频率影响_坏时间与飞点不甩飞胶囊`() {
        assertEquals(pillDragVelocity(.12f, 16), pillDragVelocity(.06f, 8), .0001f)
        assertEquals(0f, pillDragVelocity(.2f, 0), 0f)
        assertEquals(0f, pillDragVelocity(Float.NaN, 8), 0f)
        assertEquals(-8f, pillDragVelocity(-1f, 1), 0f)
    }
}
