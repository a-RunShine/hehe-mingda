package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 聚光灯请求模型与三条动作的闸门。
 *
 * 最容易回退的两条：
 * - 「继续 / 跳过」不能顺手把这一层关掉，否则每一步都要重新进场、整屏遮罩闪一下；
 * - 主按钮禁用时控制器也要拒绝「继续」，不能只靠界面把按钮画灰。
 */
class SpotlightGuideRequestTest {

    private fun request(
        objectId: String = "function-guide",
        primaryEnabled: Boolean = true,
        onContinue: () -> Unit = {},
        onSkip: () -> Unit = {},
        onExit: () -> Unit = {},
    ) = SpotlightGuideRequest(
        objectId = objectId,
        stepLabel = "第 1 步 / 共 4 步",
        title = "它会替你值守",
        body = "到了可签时段会自动签到。",
        anchor = { Rect(10f, 10f, 110f, 60f) },
        primaryEnabled = primaryEnabled,
        onContinue = onContinue,
        onSkip = onSkip,
        onExit = onExit,
    )

    @Test
    fun 聚光灯请求的变体是SPOTLIGHT_GUIDE且默认普通优先级() {
        val request = request()
        assertEquals(PopupVariant.SPOTLIGHT_GUIDE, request.variant)
        assertEquals(PopupPriority.NORMAL, request.priority)
        assertEquals(PopupEntry.PROGRAMMATIC, request.entry)
        assertNull(request.trigger)
        assertTrue(request.primaryEnabled)
    }

    @Test
    fun 动效策略把聚光灯当作整层纯淡入而不是弹窗缩放() {
        val normal = PopupMotionPolicy.resolve(
            PopupMotionInput(
                variant = PopupVariant.SPOTLIGHT_GUIDE,
                entry = PopupEntry.PROGRAMMATIC,
            ),
        )
        assertEquals(PopupMotionAction.FADE, normal.action)
        assertEquals(PopupTokens.EnterMs, normal.enterDurationMs)
        assertEquals(PopupTokens.ExitMs, normal.exitDurationMs)

        val reduced = PopupMotionPolicy.resolve(
            PopupMotionInput(
                variant = PopupVariant.SPOTLIGHT_GUIDE,
                entry = PopupEntry.PROGRAMMATIC,
                reducedMotion = true,
            ),
        )
        assertEquals(PopupMotionAction.INSTANT, reduced.action)
    }

    @Test
    fun 继续不关闭这一层并由引导就地更新下一步() {
        val controller = PopupController()
        var continued = 0
        val guide = request(onContinue = { continued++ })
        controller.show(guide)

        assertTrue(controller.continueSpotlight(guide))
        assertEquals(1, continued)
        // 仍在屏幕上：引导下一步用同一个 objectId 更新内容，而不是关掉重开。
        assertSame(guide, controller.current)
    }

    @Test
    fun 跳过这步同样不关闭这一层() {
        val controller = PopupController()
        var skipped = 0
        val guide = request(onSkip = { skipped++ })
        controller.show(guide)

        assertTrue(controller.skipSpotlight(guide))
        assertEquals(1, skipped)
        assertSame(guide, controller.current)
    }

    @Test
    fun 退出会关闭并执行回调且退场中的旧层不能再退一次() {
        val controller = PopupController()
        var exited = 0
        val guide = request(onExit = { exited++ })
        controller.show(guide)

        assertTrue(controller.exitSpotlight(guide))
        assertEquals(1, exited)
        assertNull(controller.current)

        assertFalse(controller.exitSpotlight(guide))
        assertEquals(1, exited)
    }

    @Test
    fun 主按钮禁用时继续被控制器拒绝而跳过仍可用() {
        val controller = PopupController()
        var continued = 0
        var skipped = 0
        val guide = request(
            primaryEnabled = false,
            onContinue = { continued++ },
            onSkip = { skipped++ },
        )
        controller.show(guide)

        assertFalse(controller.continueSpotlight(guide))
        assertEquals(0, continued)
        assertTrue(controller.skipSpotlight(guide))
        assertEquals(1, skipped)
    }

    @Test
    fun 队列已清空时旧层的动作全部丢弃() {
        val controller = PopupController()
        var acted = 0
        val stale = request(onContinue = { acted++ }, onSkip = { acted++ }, onExit = { acted++ })
        controller.show(stale)
        controller.dismiss()

        assertFalse(controller.continueSpotlight(stale))
        assertFalse(controller.skipSpotlight(stale))
        assertFalse(controller.exitSpotlight(stale))
        assertEquals(0, acted)
    }

    @Test
    fun 同一对象被重新展示时执行最新回调() {
        val controller = PopupController()
        var oldCalls = 0
        var newCalls = 0
        val old = request(onContinue = { oldCalls++ })
        val latest = request(onContinue = { newCalls++ })
        controller.show(old)
        controller.show(latest)

        assertTrue(controller.continueSpotlight(old))
        assertEquals(0, oldCalls)
        assertEquals(1, newCalls)
    }
}
