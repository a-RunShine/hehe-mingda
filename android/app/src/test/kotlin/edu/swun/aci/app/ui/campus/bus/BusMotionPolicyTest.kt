package edu.swun.aci.app.ui.campus.bus

import edu.swun.aci.campus.bus.BusServiceState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「减弱动态效果」的判定必须独立于页面：系统动画时长缩放为 0 时，循环与位移动画全部关闭，
 * 只留短暂透明度变化；信息本身不能少。
 */
class BusMotionPolicyTest {

    @Test
    fun directionTurnAccentIsContinuousAtReversalAndAtRestAtBothEnds() {
        assertEquals(0f, BusMotionPolicy.turnAccent(0f), 0f)
        assertEquals(1f, BusMotionPolicy.turnAccent(.5f), 0f)
        assertEquals(0f, BusMotionPolicy.turnAccent(1f), 0f)
        assertEquals(BusMotionPolicy.turnAccent(.33f), BusMotionPolicy.turnAccent(.67f), .0001f)
    }

    @Test
    fun animatorScaleZeroMeansReducedMotion() {
        assertTrue(BusMotionPolicy.reducedMotion(0f))
        assertTrue(BusMotionPolicy.reducedMotion(-1f))
        assertFalse(BusMotionPolicy.reducedMotion(0.5f))
        assertFalse(BusMotionPolicy.reducedMotion(1f))
    }

    @Test
    fun loopsOnlyRunWhenMotionIsAllowedAndServiceIsNotEnded() {
        assertTrue(BusMotionPolicy.loopsEnabled(reducedMotion = false, state = BusServiceState.POWERED))
        assertTrue(BusMotionPolicy.loopsEnabled(reducedMotion = false, state = BusServiceState.LIVE))
        assertFalse(BusMotionPolicy.loopsEnabled(reducedMotion = false, state = BusServiceState.ENDED))
        assertFalse(BusMotionPolicy.loopsEnabled(reducedMotion = true, state = BusServiceState.POWERED))
        assertFalse(BusMotionPolicy.loopsEnabled(reducedMotion = true, state = BusServiceState.LIVE))
    }

    @Test
    fun translationsAreDisabledWhenReducedMotion() {
        assertTrue(BusMotionPolicy.translationAllowed(reducedMotion = false))
        assertFalse(BusMotionPolicy.translationAllowed(reducedMotion = true))
    }
}
