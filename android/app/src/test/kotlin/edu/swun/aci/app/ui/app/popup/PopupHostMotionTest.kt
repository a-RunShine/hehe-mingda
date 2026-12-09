package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 宿主本轮实际能画的动效。
 *
 * 策略层已经会在「可见触发点的浮动卡片」上输出 MORPH（神奇动画），但 #234 只做
 * 淡入版。降级必须在宿主接缝上显式发生：动作变 FADE_RISE、内容延迟清零，
 * 而不是让绘制分支默默忽略 MORPH。
 */
class PopupHostMotionTest {

    private fun motion(
        variant: PopupVariant,
        entry: PopupEntry,
    ) = PopupMotionPolicy.resolve(
        PopupMotionInput(
            variant = variant,
            entry = entry,
            reducedMotion = false,
            triggerVisible = true,
        ),
    )

    @Test
    fun 神奇动画在宿主里降级为淡入上移且清掉内容延迟() {
        val planned = motion(PopupVariant.FLOATING_CARD, PopupEntry.VISIBLE_TRIGGER)
        assertEquals(PopupMotionAction.MORPH, planned.action)
        assertEquals(PopupTokens.MorphContentDelayMs, planned.contentDelayMs)

        val implemented = planned.asImplementedHostMotion()
        assertEquals(PopupMotionAction.FADE_RISE, implemented.action)
        assertEquals(0, implemented.contentDelayMs)
        // 时长与缓动不改：淡入版仍是 340 / 180ms 与同一个 cubic-bezier。
        assertEquals(planned.enterDurationMs, implemented.enterDurationMs)
        assertEquals(planned.exitDurationMs, implemented.exitDurationMs)
        assertEquals(planned.easing, implemented.easing)
    }

    @Test
    fun 拿到有效触发矩形时宿主保留神奇动画() {
        val planned = motion(PopupVariant.FLOATING_CARD, PopupEntry.VISIBLE_TRIGGER)
        val implemented = planned.asImplementedHostMotion(Rect(10f, 20f, 160f, 72f))
        assertEquals(PopupMotionAction.MORPH, implemented.action)
        assertEquals(PopupTokens.MorphContentDelayMs, implemented.contentDelayMs)
        assertEquals(planned, implemented)
    }

    @Test
    fun 触发矩形为空或尺寸为零时退化为淡入上移() {
        val planned = motion(PopupVariant.FLOATING_CARD, PopupEntry.VISIBLE_TRIGGER)
        listOf(
            null,
            Rect(10f, 20f, 10f, 72f),
            Rect(10f, 20f, 160f, 20f),
            Rect(Float.NaN, 20f, 160f, 72f),
        ).forEach { bounds ->
            val implemented = planned.asImplementedHostMotion(bounds)
            assertEquals("bounds=$bounds", PopupMotionAction.FADE_RISE, implemented.action)
            assertEquals("bounds=$bounds", 0, implemented.contentDelayMs)
            assertEquals(PopupTokens.EnterMs, implemented.enterDurationMs)
            assertEquals(PopupTokens.ExitMs, implemented.exitDurationMs)
        }
    }

    @Test
    fun 本来就是淡入上移的请求保持原样() {
        val planned = motion(PopupVariant.FLOATING_CARD, PopupEntry.PROGRAMMATIC)
        assertEquals(PopupMotionAction.FADE_RISE, planned.action)
        assertEquals(planned, planned.asImplementedHostMotion())
    }

    @Test
    fun 减弱动态效果仍直接切换() {
        val planned = PopupMotionPolicy.resolve(
            PopupMotionInput(
                variant = PopupVariant.FLOATING_CARD,
                entry = PopupEntry.VISIBLE_TRIGGER,
                reducedMotion = true,
                triggerVisible = true,
            ),
        )
        assertEquals(PopupMotionAction.INSTANT, planned.action)
        assertEquals(planned, planned.asImplementedHostMotion())
    }
}
