package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 动效策略：输入变体 + 入口 + 减弱动态，输出动作 / 时长 / 内容延迟。
 *
 * 「神奇动画只对带可见触发点的浮动卡片生效」是父规格 #231 里最难回退的一条，
 * 这里把它的所有退化路径都钉住；本轮不实现动画本身。
 */
class PopupMotionPolicyTest {

    private fun motion(
        variant: PopupVariant,
        entry: PopupEntry = PopupEntry.PROGRAMMATIC,
        reducedMotion: Boolean = false,
        triggerVisible: Boolean = true,
    ) = PopupMotionPolicy.resolve(
        PopupMotionInput(
            variant = variant,
            entry = entry,
            reducedMotion = reducedMotion,
            triggerVisible = triggerVisible,
        ),
    )

    @Test
    fun 对话框淡入加缩放且不计内容延迟() {
        val result = motion(PopupVariant.DIALOG)
        assertEquals(PopupMotionAction.FADE_SCALE, result.action)
        assertEquals(PopupTokens.EnterMs, result.enterDurationMs)
        assertEquals(PopupTokens.ExitMs, result.exitDurationMs)
        assertEquals(0, result.contentDelayMs)
        assertEquals(PopupTokens.Easing, result.easing)
    }

    @Test
    fun 带可见触发点的浮动卡片走神奇动画() {
        val result = motion(
            PopupVariant.FLOATING_CARD,
            entry = PopupEntry.VISIBLE_TRIGGER,
            triggerVisible = true,
        )
        assertEquals(PopupMotionAction.MORPH, result.action)
        assertEquals(PopupTokens.EnterMs, result.enterDurationMs)
        assertEquals(PopupTokens.ExitMs, result.exitDurationMs)
        assertEquals(PopupTokens.MorphContentDelayMs, result.contentDelayMs)
        assertEquals(PopupTokens.Easing, result.easing)
    }

    @Test
    fun 触发器不可见时神奇动画退化为淡入上移() {
        val result = motion(
            PopupVariant.FLOATING_CARD,
            entry = PopupEntry.VISIBLE_TRIGGER,
            triggerVisible = false,
        )
        assertEquals(PopupMotionAction.FADE_RISE, result.action)
        assertEquals(0, result.contentDelayMs)
    }

    @Test
    fun 通知入口即使带触发点也不做神奇动画() {
        val result = motion(
            PopupVariant.FLOATING_CARD,
            entry = PopupEntry.NOTIFICATION,
            triggerVisible = true,
        )
        assertEquals(PopupMotionAction.FADE_RISE, result.action)
        assertEquals(0, result.contentDelayMs)
    }

    @Test
    fun 程序化入口的浮动卡片淡入上移() {
        val result = motion(PopupVariant.FLOATING_CARD, entry = PopupEntry.PROGRAMMATIC)
        assertEquals(PopupMotionAction.FADE_RISE, result.action)
        assertEquals(0, result.contentDelayMs)
    }

    @Test
    fun 底部弹层从底部滑入() {
        val result = motion(PopupVariant.BOTTOM_SHEET)
        assertEquals(PopupMotionAction.SLIDE_UP, result.action)
        assertEquals(PopupTokens.EnterMs, result.enterDurationMs)
        assertEquals(PopupTokens.ExitMs, result.exitDurationMs)
        assertEquals(0, result.contentDelayMs)
    }

    @Test
    fun 全屏页淡入加轻微上移() {
        val result = motion(PopupVariant.FULL_SCREEN)
        assertEquals(PopupMotionAction.FADE_RISE, result.action)
        assertEquals(PopupTokens.EnterMs, result.enterDurationMs)
        assertEquals(PopupTokens.ExitMs, result.exitDurationMs)
        assertEquals(0, result.contentDelayMs)
    }

    @Test
    fun 减弱动态效果时所有变体都直接切换() {
        PopupVariant.entries.forEach { variant ->
            PopupEntry.entries.forEach { entry ->
                val result = motion(
                    variant,
                    entry = entry,
                    reducedMotion = true,
                    triggerVisible = true,
                )
                assertEquals("variant=$variant entry=$entry", PopupMotionAction.INSTANT, result.action)
                assertEquals(0, result.enterDurationMs)
                assertEquals(0, result.exitDurationMs)
                assertEquals(0, result.contentDelayMs)
                assertNull(result.easing)
            }
        }
    }

    @Test
    fun 神奇动画的内容延迟严格长于零且短于进入时长() {
        val result = motion(
            PopupVariant.FLOATING_CARD,
            entry = PopupEntry.VISIBLE_TRIGGER,
        )
        assertEquals(190, result.contentDelayMs)
        assert(result.contentDelayMs > 0)
        assert(result.contentDelayMs < result.enterDurationMs)
    }
}
