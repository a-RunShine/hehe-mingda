package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 浮动卡片降级策略：小屏（宽 < 360dp）或横屏高度不足（高 < 480dp）时返回底部弹层。
 *
 * 边界两侧都要钉住，否则把 `<` 写成 `<=` 不会有人发现。宿主是否真的消费这个结果
 * 由 `tests/test_android_popup_contract.py` 的「降级接到真实渲染分支」守门；
 * 这里只验证阈值本身。
 */
class FloatingCardLayoutPolicyTest {

    private fun layout(widthDp: Float, heightDp: Float) =
        FloatingCardLayoutPolicy.resolve(widthDp, heightDp)

    @Test
    fun 竖屏常见手机保持浮动卡片() {
        assertEquals(
            FloatingCardLayout.FLOATING_CARD,
            layout(widthDp = 360f, heightDp = 800f),
        )
    }

    @Test
    fun 宽度差一点点就降级为底部弹层() {
        assertEquals(
            FloatingCardLayout.BOTTOM_SHEET,
            layout(widthDp = 359f, heightDp = 800f),
        )
    }

    @Test
    fun 横屏高度不足降级为底部弹层() {
        assertEquals(
            FloatingCardLayout.BOTTOM_SHEET,
            layout(widthDp = 800f, heightDp = 479f),
        )
    }

    @Test
    fun 横屏高度刚好够仍保持浮动卡片() {
        assertEquals(
            FloatingCardLayout.FLOATING_CARD,
            layout(widthDp = 800f, heightDp = 480f),
        )
    }

    @Test
    fun 竖屏矮但宽度足够不因高度降级() {
        // 竖屏时高度小于阈值不该触发「横屏高度不足」这条规则。
        assertEquals(
            FloatingCardLayout.FLOATING_CARD,
            layout(widthDp = 400f, heightDp = 470f),
        )
    }

    @Test
    fun 平板横屏高度充足保持浮动卡片() {
        assertEquals(
            FloatingCardLayout.FLOATING_CARD,
            layout(widthDp = 1280f, heightDp = 800f),
        )
    }

    @Test
    fun 正方形视口不当作横屏() {
        assertEquals(
            FloatingCardLayout.FLOATING_CARD,
            layout(widthDp = 480f, heightDp = 480f),
        )
    }
}
