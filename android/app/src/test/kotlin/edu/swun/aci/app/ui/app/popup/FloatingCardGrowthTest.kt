package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 浮动卡片「顶边固定、向下长高」的纵向补偿（#240）。
 *
 * 卡片在可用区域里居中：高度每增加 Δ，顶边会向上移动 Δ/2。补偿同样的距离，
 * 顶边就固定不动。纯整数运算，JVM 单测直接断言。
 */
class FloatingCardGrowthTest {
    private fun offset(open: Int, current: Int, usable: Int = 2_000): Int {
        val anchor = FloatingCardGrowth()
        anchor.verticalOffsetPx(open, usable)
        return anchor.verticalOffsetPx(current, usable)
    }


    @Test
    fun 高度不变时不补偿() {
        assertEquals(0, offset(600, 600))
    }

    @Test
    fun 变高时向下补偿一半的增量() {
        assertEquals("变高 300px，顶边固定就要下移 150px", 150, offset(600, 900))
        assertEquals(1, offset(600, 603))
    }

    @Test
    fun 变矮时向上补偿一半的减量() {
        assertEquals(-150, offset(900, 600))
    }

    @Test
    fun 还没有打开高度时不做补偿() {
        assertEquals("首帧不知道自己的打开高度，不能拿自身高度把自己推走", 0, offset(0, 600))
        assertEquals(0, offset(-1, 600))
    }

    @Test
    fun footerStaysInTheUsableCardRegionWhenContentFillsOrNearlyFillsIt() {
        for (current in listOf(450, 500, 550, 599, 600)) {
            val usable = 600
            val centeredTop = (usable - current) / 2
            val finalTop = centeredTop + offset(200, current, usable)
            assertTrue("footer at ${finalTop + current}, safe bottom $usable",
                finalTop + current <= usable)
        }
    }
    @Test
    fun viewportShrinkAndRegrowReuseTheOriginalAnchorWithoutDrift() {
        val anchor = FloatingCardGrowth()
        assertEquals(0, anchor.verticalOffsetPx(200, 1_000))
        assertEquals(100, anchor.verticalOffsetPx(400, 1_000))
        assertEquals(10, anchor.verticalOffsetPx(400, 420))
        assertEquals(0, anchor.verticalOffsetPx(400, 400))
        assertEquals(100, anchor.verticalOffsetPx(400, 1_000))
    }

}
