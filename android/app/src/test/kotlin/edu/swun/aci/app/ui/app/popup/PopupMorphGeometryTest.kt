package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 神奇动画的纯几何与内容淡入排期。
 *
 * 真机上的观感没法在 JVM 里断言，但「起点 / 终点 / 进度 0 / 进度 1 / 内容延迟」
 * 这些边界都是纯函数，必须在这里钉死：#235 的形变外壳一旦算错，卡片会从错误的
 * 位置或错误的尺寸长出来，而编译器和界面崩溃都发现不了。
 */
class PopupMorphGeometryTest {

    private val start = Rect(left = 300f, top = 40f, right = 450f, bottom = 92f)
    private val end = Rect(left = 16f, top = 400f, right = 1064f, bottom = 1500f)

    private fun assertRectEquals(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left, 0.001f)
        assertEquals(expected.top, actual.top, 0.001f)
        assertEquals(expected.right, actual.right, 0.001f)
        assertEquals(expected.bottom, actual.bottom, 0.001f)
    }

    @Test
    fun 起点矩形为空零尺寸或坐标非有限数时不可形变() {
        assertFalse(PopupMorphGeometry.isUsable(null))
        assertFalse(PopupMorphGeometry.isUsable(Rect(10f, 10f, 10f, 50f)))
        assertFalse(PopupMorphGeometry.isUsable(Rect(10f, 10f, 50f, 10f)))
        assertFalse(PopupMorphGeometry.isUsable(Rect(Float.NaN, 10f, 50f, 50f)))
        assertFalse(PopupMorphGeometry.isUsable(Rect(0f, 0f, Float.POSITIVE_INFINITY, 50f)))
        assertTrue(PopupMorphGeometry.isUsable(start))
    }

    @Test
    fun 进度零返回起点矩形() {
        assertRectEquals(start, PopupMorphGeometry.lerp(start, end, 0f))
    }

    @Test
    fun 进度一返回终点矩形() {
        assertRectEquals(end, PopupMorphGeometry.lerp(start, end, 1f))
    }

    @Test
    fun 进度中点位置与尺寸同时取中值() {
        val mid = PopupMorphGeometry.lerp(start, end, 0.5f)
        assertEquals(158f, mid.left, 0.001f)
        assertEquals(220f, mid.top, 0.001f)
        assertEquals(757f, mid.right, 0.001f)
        assertEquals(796f, mid.bottom, 0.001f)
        assertEquals((start.width + end.width) / 2f, mid.width, 0.001f)
        assertEquals((start.height + end.height) / 2f, mid.height, 0.001f)
    }

    @Test
    fun 进度越界被夹到零到一() {
        assertRectEquals(start, PopupMorphGeometry.lerp(start, end, -3f))
        assertRectEquals(end, PopupMorphGeometry.lerp(start, end, 4f))
    }

    @Test
    fun 图层变换在进度零时把卡片画成起点矩形() {
        val transform = PopupMorphGeometry.layerTransform(start, end, 0f)
        // 卡片按 end 布局，缩放后左上角加上平移应回到 start 的左上角。
        assertEquals(start.left, end.left + transform.translationX, 0.001f)
        assertEquals(start.top, end.top + transform.translationY, 0.001f)
        assertEquals(start.width, end.width * transform.scaleX, 0.001f)
        assertEquals(start.height, end.height * transform.scaleY, 0.001f)
    }

    @Test
    fun 图层变换在进度一时是恒等变换() {
        val transform = PopupMorphGeometry.layerTransform(start, end, 1f)
        assertEquals(MorphLayerTransform.Identity, transform)
    }

    @Test
    fun 图层变换画出的矩形与位置尺寸插值一致() {
        val t = 0.37f
        val transform = PopupMorphGeometry.layerTransform(start, end, t)
        val drawn = Rect(
            left = end.left + transform.translationX,
            top = end.top + transform.translationY,
            right = end.left + transform.translationX + end.width * transform.scaleX,
            bottom = end.top + transform.translationY + end.height * transform.scaleY,
        )
        assertRectEquals(PopupMorphGeometry.lerp(start, end, t), drawn)
    }

    @Test
    fun 内容延迟与淡入时长符合令牌() {
        val fade = PopupMorphGeometry.contentFade(
            enterMs = PopupTokens.EnterMs,
            contentDelayMs = PopupTokens.MorphContentDelayMs,
        )
        assertEquals(190, fade.delayMs)
        assertEquals(150, fade.durationMs)
    }

    @Test
    fun 内容延迟不会超过进入时长() {
        val fade = PopupMorphGeometry.contentFade(enterMs = 100, contentDelayMs = 500)
        assertEquals(100, fade.delayMs)
        assertEquals(0, fade.durationMs)
    }
}
