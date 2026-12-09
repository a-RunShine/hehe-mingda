package edu.swun.aci.app.ui.app

import edu.swun.aci.app.widget.WidgetClicks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 冷启动策略：桌面图标首次进入才播，其余入口直接落到引导 / 登录 / 首页。
 */
class ColdStartPolicyTest {

    @Test
    fun 桌面图标冷启动按引导登录首页分流且播放() {
        val onboard = decide(onboarded = false, admitsHome = false)
        assertTrue(onboard.playColdStartAnimation)
        assertEquals(ColdStartRoute.ONBOARD, onboard.route)

        val login = decide(onboarded = true, admitsHome = false)
        assertTrue(login.playColdStartAnimation)
        assertEquals(ColdStartRoute.LOGIN, login.route)

        val home = decide(onboarded = true, admitsHome = true)
        assertTrue(home.playColdStartAnimation)
        assertEquals(ColdStartRoute.HOME, home.route)
    }

    @Test
    fun 还没走过引导时不进首页() {
        val decision = decide(onboarded = false, admitsHome = true)
        assertEquals(ColdStartRoute.ONBOARD, decision.route)
        assertTrue(decision.playColdStartAnimation)
    }

    @Test
    fun 进程恢复不播但仍进首页() {
        val decision = decide(fresh = false, onboarded = true, admitsHome = true)
        assertFalse(decision.playColdStartAnimation)
        assertEquals(ColdStartRoute.HOME, decision.route)
    }

    @Test
    fun 通知深链不播冷启动() {
        val decision = decide(deepLink = true, onboarded = true, admitsHome = false)
        assertFalse(decision.playColdStartAnimation)
        assertEquals(ColdStartRoute.LOGIN, decision.route)
    }

    @Test
    fun 桌面组件标记不播冷启动() {
        val (key, marked) = WidgetClicks.launchExtra()
        assertEquals("edu.swun.aci.EXTRA_FROM_WIDGET", WidgetClicks.EXTRA_FROM_WIDGET)
        assertEquals(WidgetClicks.EXTRA_FROM_WIDGET, key)
        assertTrue(marked)
        assertNotEquals("edu.swun.aci.app.extra.TARGET_KIND", key)

        val fromWidget = decide(widget = marked, onboarded = true, admitsHome = true)
        assertFalse(fromWidget.playColdStartAnimation)
        assertEquals(ColdStartRoute.HOME, fromWidget.route)

        val notWidget = decide(widget = false, onboarded = true, admitsHome = true)
        assertTrue(notWidget.playColdStartAnimation)
    }

    @Test
    fun 减弱动态效果不播冷启动() {
        listOf(0f, -0f, -1f).forEach { scale ->
            val decision = decide(scale = scale, onboarded = true, admitsHome = false)
            assertFalse("scale=$scale", decision.playColdStartAnimation)
            assertEquals(ColdStartRoute.LOGIN, decision.route)
        }
        assertTrue(decide(scale = 0.01f).playColdStartAnimation)
        assertTrue(decide(scale = 1f).playColdStartAnimation)
    }

    @Test
    fun 四个条件缺一就不播且目标页不变() {
        val skipped = listOf(
            decide(fresh = false, onboarded = true, admitsHome = false),
            decide(deepLink = true, onboarded = true, admitsHome = false),
            decide(widget = true, onboarded = true, admitsHome = false),
            decide(scale = 0f, onboarded = true, admitsHome = false),
        )
        skipped.forEach { decision ->
            assertFalse(decision.playColdStartAnimation)
            assertEquals(ColdStartRoute.LOGIN, decision.route)
        }
    }

    private fun decide(
        fresh: Boolean = true,
        deepLink: Boolean = false,
        widget: Boolean = false,
        scale: Float = 1f,
        onboarded: Boolean = true,
        admitsHome: Boolean = true,
    ): ColdStartDecision = ColdStartPolicy.decide(
        isFreshProcessLaunch = fresh,
        hasNotificationDeepLink = deepLink,
        isFromWidget = widget,
        animatorDurationScale = scale,
        onboarded = onboarded,
        admitsHome = admitsHome,
    )
}
