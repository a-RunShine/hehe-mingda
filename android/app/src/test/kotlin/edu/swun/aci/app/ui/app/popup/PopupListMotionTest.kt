package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 列表插入动画的时长 / 减弱动态分支（#240 / 父规格 #231 第 10 节）。
 *
 * 纯 JVM 单测：界面层只读策略结果，不再自己判断每段动画该不该播。
 */
class PopupListMotionTest {

    @Test
    fun 正常动效使用规格里的四段时长() {
        val motion = PopupListMotionPolicy.resolve(reducedMotion = false)

        assertTrue(motion.animate)
        assertEquals(240, motion.insertDurationMs)
        assertEquals(160, motion.crossfadeDurationMs)
        assertEquals(600, motion.pulseDurationMs)
        assertEquals(240, motion.scrollDurationMs)
        assertEquals("新行从上方 7dp 滑入", 7.dp, motion.insertRise)
    }

    @Test
    fun 减弱动态效果时全部直接切换() {
        val motion = PopupListMotionPolicy.resolve(reducedMotion = true)

        assertFalse("新行不展开、不滑动、不脉冲", motion.animate)
        assertEquals(0, motion.insertDurationMs)
        assertEquals(0, motion.crossfadeDurationMs)
        assertEquals(0, motion.pulseDurationMs)
        assertEquals(0, motion.scrollDurationMs)
        assertEquals(0.dp, motion.insertRise)
    }

    @Test
    fun 时长来自弹窗令牌而不是调用方覆盖() {
        assertEquals(240, PopupTokens.ListInsertMs)
        assertEquals(160, PopupTokens.ListHeaderCrossfadeMs)
        assertEquals(600, PopupTokens.ListPulseMs)
        assertEquals(240, PopupTokens.ListScrollMs)
        assertEquals(7.dp, PopupTokens.ListInsertRise)
    }
}
