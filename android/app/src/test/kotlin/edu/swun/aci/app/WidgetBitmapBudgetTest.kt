package edu.swun.aci.app

import edu.swun.aci.app.widget.WidgetBitmapBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4×2 在 3.5 倍密度下大约 875×385，ARGB_8888 约 1.29MB，超过 Binder 事务预算。
 *
 * 小图必须原样返回：如果 [WidgetBitmapBudget.fit] 无脑缩小，第二条会红。
 * 大图必须收进 1MB：如果原样返回，第一条会红。
 */
class WidgetBitmapBudgetTest {

    @Test
    fun `高密度 4x2 位图被收进 1MB 以内`() {
        val rawW = 875
        val rawH = 385
        assertTrue(WidgetBitmapBudget.byteSize(rawW, rawH) > WidgetBitmapBudget.MAX_BYTES)
        assertTrue(WidgetBitmapBudget.MAX_BYTES <= 1_000_000)
        val (width, height) = WidgetBitmapBudget.fit(rawW, rawH)
        assertTrue(WidgetBitmapBudget.byteSize(width, height) <= WidgetBitmapBudget.MAX_BYTES)
        assertTrue(width < rawW && height < rawH)
        val rawRatio = rawW.toDouble() / rawH.toDouble()
        val fitRatio = width.toDouble() / height.toDouble()
        assertTrue(Math.abs(rawRatio - fitRatio) < 0.05)
    }

    @Test
    fun `没超预算的位图保持原尺寸`() {
        assertEquals(100 to 100, WidgetBitmapBudget.fit(100, 100))
        assertTrue(WidgetBitmapBudget.byteSize(100, 100) < WidgetBitmapBudget.MAX_BYTES)
    }
}
