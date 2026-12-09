package edu.swun.aci.app.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 登录 / 首次引导该由全屏页承载什么：来源与「能不能关」的纯逻辑。
 *
 * 这一层不碰 Compose：登录是否同步中、当前有没有覆盖层，都在这里落成
 * [FullScreenSpec]，宿主只负责画。
 */
class FullScreenPlannerTest {

    private fun plan(
        onboarded: Boolean = true,
        loggedIn: Boolean = true,
        overlay: Overlay = Overlay.NONE,
        syncing: Boolean = false,
    ): FullScreenSpec? = FullScreenPlanner.plan(
        onboarded = onboarded,
        loggedIn = loggedIn,
        overlay = overlay,
        syncing = syncing,
    )

    @Test
    fun 首登强制引导且没有退路() {
        val spec = plan(onboarded = false, loggedIn = false)
        assertEquals(FullScreenSpec.Onboard(canClose = false), spec)
    }

    @Test
    fun 未登录时强制登录且返回键不退出() {
        val spec = plan(loggedIn = false)
        assertEquals(FullScreenSpec.Login(canClose = false, busy = false), spec)
    }

    @Test
    fun 未登录同步中仍然不能退出() {
        val spec = plan(loggedIn = false, syncing = true)
        assertEquals(FullScreenSpec.Login(canClose = false, busy = true), spec)
    }

    @Test
    fun 已登录从我的重开登录页可以关闭() {
        val spec = plan(overlay = Overlay.LOGIN, syncing = false)
        assertEquals(FullScreenSpec.Login(canClose = true, busy = false), spec)
    }

    @Test
    fun 已登录重开登录页同步中不能退出() {
        val spec = plan(overlay = Overlay.LOGIN, syncing = true)
        assertEquals(FullScreenSpec.Login(canClose = true, busy = true), spec)
    }

    @Test
    fun 已登录重读须知可以关闭且不用再登录() {
        val spec = plan(overlay = Overlay.ONBOARD)
        assertEquals(FullScreenSpec.Onboard(canClose = true), spec)
    }

    @Test
    fun 已登录且没有覆盖层时没有全屏页() {
        assertNull(plan())
    }

    @Test
    fun 登录与引导使用不同对象标识() {
        val login = FullScreenSpec.Login(canClose = false, busy = false)
        val onboard = FullScreenSpec.Onboard(canClose = false)
        assertNotEquals(login.objectId, onboard.objectId)
        assertTrue(login.objectId.isNotBlank())
        assertTrue(onboard.objectId.isNotBlank())
    }
}
