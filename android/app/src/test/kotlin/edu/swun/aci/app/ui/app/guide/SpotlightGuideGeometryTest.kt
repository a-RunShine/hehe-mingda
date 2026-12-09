package edu.swun.aci.app.ui.app.guide

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 聚光灯的纯几何：洞口钳制、气泡上 / 下 / 居中、洞外四块遮罩。
 *
 * 界面算错不会崩，只会把洞画到屏幕外、气泡压住目标、或者遮罩盖住洞口导致
 * 目标点不动 —— 这些在编译期和 JVM 运行时都发现不了，只能在这里钉住。
 */
class SpotlightGuideGeometryTest {

    private val window = Rect(0f, 0f, 1000f, 2000f)

    private fun assertRectEquals(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left, 0.001f)
        assertEquals(expected.top, actual.top, 0.001f)
        assertEquals(expected.right, actual.right, 0.001f)
        assertEquals(expected.bottom, actual.bottom, 0.001f)
    }

    @Test
    fun 锚点为空零尺寸或坐标非有限数时不算可用() {
        assertTrue(SpotlightGuideGeometry.isUsable(Rect(10f, 10f, 50f, 50f)))
        listOf(
            null,
            Rect(10f, 10f, 10f, 50f),
            Rect(10f, 10f, 50f, 10f),
            Rect(Float.NaN, 10f, 50f, 50f),
            Rect(0f, 0f, Float.POSITIVE_INFINITY, 50f),
        ).forEach { assertTrue("应判为不可用：$it", !SpotlightGuideGeometry.isUsable(it)) }
    }

    @Test
    fun 洞口在目标控件外扩后保留圆角所需的留白() {
        val hole = SpotlightGuideGeometry.hole(
            anchor = Rect(100f, 100f, 300f, 200f),
            window = window,
            paddingPx = 20f,
        )
        assertRectEquals(Rect(80f, 80f, 320f, 220f), hole!!)
    }

    @Test
    fun 目标控件贴在窗口边缘时洞口被钳进窗口() {
        val hole = SpotlightGuideGeometry.hole(
            anchor = Rect(-50f, 1900f, 100f, 1990f),
            window = window,
            paddingPx = 20f,
        )
        assertRectEquals(Rect(0f, 1880f, 120f, 2000f), hole!!)
    }

    @Test
    fun 目标控件完全在窗口外或锚点不可用时不产洞() {
        assertNull(
            SpotlightGuideGeometry.hole(
                anchor = Rect(1100f, 100f, 1200f, 200f),
                window = window,
                paddingPx = 20f,
            ),
        )
        assertNull(SpotlightGuideGeometry.hole(anchor = null, window = window, paddingPx = 20f))
        assertNull(SpotlightGuideGeometry.hole(anchor = Rect(10f, 10f, 10f, 10f), window = window, paddingPx = 20f))
    }

    @Test
    fun 气泡优先放在洞口下方() {
        val placement = SpotlightGuideGeometry.bubble(
            hole = Rect(100f, 100f, 300f, 200f),
            window = window,
            bubbleSize = Size(400f, 300f),
            gapPx = 12f,
            marginPx = 20f,
        )
        assertEquals(SpotlightBubbleSide.BELOW, placement.side)
        assertRectEquals(Rect(20f, 212f, 420f, 512f), placement.rect)
    }

    @Test
    fun 下方放不下时改放洞口上方() {
        val placement = SpotlightGuideGeometry.bubble(
            hole = Rect(100f, 1600f, 300f, 1700f),
            window = window,
            bubbleSize = Size(400f, 300f),
            gapPx = 12f,
            marginPx = 20f,
        )
        assertEquals(SpotlightBubbleSide.ABOVE, placement.side)
        assertRectEquals(Rect(20f, 1288f, 420f, 1588f), placement.rect)
    }

    @Test
    fun 上下都放不下时气泡居中且不越出窗口() {
        val placement = SpotlightGuideGeometry.bubble(
            hole = Rect(100f, 850f, 300f, 950f),
            window = window,
            bubbleSize = Size(400f, 1100f),
            gapPx = 12f,
            marginPx = 20f,
        )
        assertEquals(SpotlightBubbleSide.CENTERED, placement.side)
        assertRectEquals(Rect(300f, 450f, 700f, 1550f), placement.rect)
    }

    @Test
    fun 锚点不可用时气泡居中而不是白屏() {
        val placement = SpotlightGuideGeometry.bubble(
            hole = null,
            window = window,
            bubbleSize = Size(400f, 300f),
            gapPx = 12f,
            marginPx = 20f,
        )
        assertEquals(SpotlightBubbleSide.CENTERED, placement.side)
        assertRectEquals(Rect(300f, 850f, 700f, 1150f), placement.rect)
    }

    @Test
    fun 气泡水平方向对齐洞口但被边距钳住() {
        val placement = SpotlightGuideGeometry.bubble(
            hole = Rect(900f, 100f, 950f, 200f),
            window = window,
            bubbleSize = Size(400f, 300f),
            gapPx = 12f,
            marginPx = 20f,
        )
        assertEquals(580f, placement.rect.left, 0.001f)
        assertEquals(980f, placement.rect.right, 0.001f)
    }

    @Test
    fun 气泡比可用宽度宽时先收窄到可用宽度() {
        val placement = SpotlightGuideGeometry.bubble(
            hole = null,
            window = window,
            bubbleSize = Size(2000f, 300f),
            gapPx = 12f,
            marginPx = 20f,
        )
        assertEquals(960f, placement.rect.width, 0.001f)
        assertEquals(20f, placement.rect.left, 0.001f)
        assertEquals(980f, placement.rect.right, 0.001f)
    }

    @Test
    fun 洞外四块正好是窗口减洞且互不重叠也不盖住洞() {
        val hole = Rect(100f, 100f, 300f, 200f)
        val bands = SpotlightGuideGeometry.scrimBands(hole, window)
        assertEquals(4, bands.size)
        bands.forEach { band ->
            val overlap = band.intersect(hole)
            assertTrue(
                "遮罩不能盖住洞口：$band 与 $hole 的交集是 $overlap",
                overlap.width <= 0.001f || overlap.height <= 0.001f,
            )
        }
        val total = bands.sumOf { (it.width * it.height).toDouble() }
        val expected = window.width * window.height - hole.width * hole.height
        assertEquals(expected.toDouble(), total, 0.001)
    }

    @Test
    fun 锚点不可用时整块窗口都是遮罩且页面整体不可点() {
        assertEquals(listOf(window), SpotlightGuideGeometry.scrimBands(null, window))
    }

    @Test
    fun 无效窗口不返回任何遮罩() {
        assertTrue(
            SpotlightGuideGeometry.scrimBands(
                hole = Rect(0f, 0f, 10f, 10f),
                window = Rect(0f, 0f, 0f, 0f),
            ).isEmpty(),
        )
    }
}
