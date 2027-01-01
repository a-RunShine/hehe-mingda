package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底部弹层的下滑关闭规则：父规格 #231 只写了两句「下滑能关」和
 * 「下滑只在内容滚到顶部时响应」。这里把「什么位移交给弹层、松手关不关」
 * 全部钉在纯逻辑上，不依赖真机手势。
 */
class PopupSheetDragPolicyTest {


    @Test
    fun exitBeginsAtReleasedOffsetAndDoesNotJumpBackTowardRest() {
        val release = 150f
        val samples = listOf(1f, .8f, .5f, .2f, 0f).map { PopupSheetDragPolicy.offset(600f, it, release) }
        assertEquals(release, samples.first(), .001f)
        assertEquals(600f, samples.last(), .001f)
        assertTrue(samples.zipWithNext().all { (a, b) -> b > a })
        assertEquals(375f, samples[2], .001f)
    }

    @Test
    fun directManipulationHasNoLagAndFullyOffscreenReleaseDoesNotBacktrack() {
        for (drag in listOf(0f, 12f, 97f, 180f, 800f)) {
            assertEquals(drag, PopupSheetDragPolicy.offset(600f, 1f, drag), .001f)
        }
        assertEquals(800f, PopupSheetDragPolicy.offset(600f, .3f, 800f), .001f)
    }

    @Test
    fun 内容在顶部时向下拖交给弹层() {
        assertTrue(PopupSheetDragPolicy.respondsToDrag(atTop = true, pullPx = 0f, dy = 12f))
    }

    @Test
    fun 内容不在顶部时向下拖不关弹层_先让内容滚回顶部() {
        assertFalse(PopupSheetDragPolicy.respondsToDrag(atTop = false, pullPx = 0f, dy = 12f))
    }

    @Test
    fun 弹层已经被拉下来后向上拖把弹层推回去() {
        assertTrue(PopupSheetDragPolicy.respondsToDrag(atTop = true, pullPx = 40f, dy = -10f))
    }

    @Test
    fun 弹层没被拉动时向上拖不拦截内容滚动() {
        assertFalse(PopupSheetDragPolicy.respondsToDrag(atTop = true, pullPx = 0f, dy = -10f))
    }

    @Test
    fun 零位移不响应() {
        assertFalse(PopupSheetDragPolicy.respondsToDrag(atTop = true, pullPx = 30f, dy = 0f))
    }


    private fun dismiss(
        pullPx: Float,
        velocityY: Float = 0f,
    ) = PopupSheetDragPolicy.shouldDismiss(
        pullPx = pullPx,
        dismissThresholdPx = 300f,
        velocityY = velocityY,
        flingThresholdPx = 4000f,
        minimumDragPx = 24f,
    )

    @Test
    fun 拉过距离阈值就关闭_不看速度() {
        assertTrue(dismiss(pullPx = 300f, velocityY = 0f))
        assertTrue(dismiss(pullPx = 301f, velocityY = -100f))
    }

    @Test
    fun 没拉够但向下甩得够快也关闭() {
        assertTrue(dismiss(pullPx = 120f, velocityY = 4000f))
        assertTrue(dismiss(pullPx = 120f, velocityY = 5000f))
    }

    @Test
    fun 距离和速度都不够时不关闭() {
        assertFalse(dismiss(pullPx = 120f, velocityY = 3999f))
        assertFalse(dismiss(pullPx = 120f, velocityY = 0f))
    }

    @Test
    fun 低于最小拖动距离时甩得再快也不关_避免误触() {
        assertFalse(dismiss(pullPx = 24f, velocityY = 9000f))
        assertFalse(dismiss(pullPx = 10f, velocityY = 9000f))
    }

    @Test
    fun 向上甩不触发关闭() {
        assertFalse(dismiss(pullPx = 120f, velocityY = -4000f))
    }

    @Test
    fun 阈值边界是包含的() {
        // 距离阈值包含等号；甩速阈值也包含等号。
        assertTrue(dismiss(pullPx = 300f, velocityY = 0f))
        assertTrue(dismiss(pullPx = 24.1f, velocityY = 4000f))
    }
}
