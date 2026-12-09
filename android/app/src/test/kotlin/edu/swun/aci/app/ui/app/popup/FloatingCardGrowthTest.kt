package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 浮动卡片「顶边固定、向下长高」的纵向补偿（#240）。
 *
 * 卡片在可用区域里居中：高度每增加 Δ，顶边会向上移动 Δ/2。补偿同样的距离，
 * 顶边就固定不动。纯整数运算，JVM 单测直接断言。
 */
class FloatingCardGrowthTest {

    @Test
    fun 高度不变时不补偿() {
        assertEquals(0, FloatingCardGrowth.verticalOffsetPx(600, 600))
    }

    @Test
    fun 变高时向下补偿一半的增量() {
        assertEquals("变高 300px，顶边固定就要下移 150px", 150, FloatingCardGrowth.verticalOffsetPx(600, 900))
        assertEquals(1, FloatingCardGrowth.verticalOffsetPx(600, 603))
    }

    @Test
    fun 变矮时向上补偿一半的减量() {
        assertEquals(-150, FloatingCardGrowth.verticalOffsetPx(900, 600))
    }

    @Test
    fun 还没有打开高度时不做补偿() {
        assertEquals("首帧不知道自己的打开高度，不能拿自身高度把自己推走", 0, FloatingCardGrowth.verticalOffsetPx(0, 600))
        assertEquals(0, FloatingCardGrowth.verticalOffsetPx(-1, 600))
    }
}
