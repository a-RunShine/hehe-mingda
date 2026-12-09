package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 视觉令牌：数值就是父规格 #231 里写死的那几个，改视觉必须先改规格。
 * 令牌集中在模块内，调用方不能逐个覆盖。
 */
class PopupTokensTest {

    @Test
    fun 遮罩淡入到语义scrim满浓度() {
        // #318 起遮罩浓度由语义 scrim 自带 alpha 决定；弹窗只负责从 0 淡入到 1。
        assertEquals(1f, PopupTokens.ScrimAlpha, 0.0001f)
    }

    @Test
    fun 对话框圆角20dp且不动浮动卡片与弹层令牌() {
        assertEquals(20.dp, PopupTokens.DialogCorner)
        assertEquals(26.dp, PopupTokens.FloatingCardCorner)
        assertEquals(24.dp, PopupTokens.BottomSheetCorner)
    }

    @Test
    fun 进出时长与内容延迟() {
        assertEquals(340, PopupTokens.EnterMs)
        assertEquals(180, PopupTokens.ExitMs)
        assertEquals(190, PopupTokens.MorphContentDelayMs)
    }

    @Test
    fun 缓动是规格里的cubicBezier() {
        assertEquals(PopupEasing(0.2f, 0.8f, 0.2f, 1f), PopupTokens.Easing)
    }

    @Test
    fun 边距与平板最大宽度() {
        assertEquals(16.dp, PopupTokens.SideMargin)
        assertEquals(560.dp, PopupTokens.MaxContentWidth)
    }

    @Test
    fun 浮动卡片上移8dp且上下各留16dp() {
        assertEquals(8.dp, PopupTokens.FloatingCardEnterRise)
        assertEquals(16.dp, PopupTokens.FloatingCardVerticalMargin)
        assertEquals(12.dp, PopupTokens.FloatingCardContentGap)
    }

    @Test
    fun 对话框进场缩放是096不过冲() {
        assertEquals(0.96f, PopupTokens.DialogEnterScale, 0.0001f)
    }

    @Test
    fun 底部弹层最高九成且下滑阈值写死() {
        assertEquals(0.9f, PopupTokens.BottomSheetMaxHeightFraction, 0.0001f)
        assertEquals(90.dp, PopupTokens.BottomSheetDismissDistance)
        assertEquals(1200.dp, PopupTokens.BottomSheetFlingVelocity)
        assertEquals(8.dp, PopupTokens.BottomSheetMinDragDistance)
        assertEquals(20.dp, PopupTokens.BottomSheetHorizontalPadding)
    }

    @Test
    fun 全屏页进场只轻微上移() {
        assertEquals(8.dp, PopupTokens.FullScreenEnterRise)
        assertTrue(PopupTokens.FullScreenEnterRise > 0.dp)
        assertTrue("全屏页上移必须是「轻微」，不能变成整屏滑入",
            PopupTokens.FullScreenEnterRise < PopupTokens.DialogCorner)
    }
}
