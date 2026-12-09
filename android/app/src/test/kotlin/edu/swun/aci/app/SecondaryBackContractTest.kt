package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.LoginFailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 二级页返回路径的**契约**（#126：所有二级页面与先锋面板都要有界面返回 + 系统返回）。
 *
 * 为什么用纯函数守：Compose 的 `BackHandler` 在 JVM 单测里观察不到（需要 Robolectric
 * / 真机），而「返回键退不出去」「点了没反应」在真机上表现为 App 直接退出 ——
 * 用户只会说「它闪退了」。这里把「这一层该不该有返回、返回到哪」算清楚，
 * 源码侧再由 tests/test_android_source_contract.py 钉住对应调用点存在。
 */
class SecondaryBackContractTest {

    @Test
    fun 引导层首次启动不给返回_从关于重进才给() {
        assertEquals(null, SecondaryBackContract.backTarget(SecondaryLayer.ONBOARD_FIRST_LAUNCH))
        assertEquals(
            SecondaryLayer.BASE,
            SecondaryBackContract.backTarget(SecondaryLayer.ONBOARD_FROM_ABOUT),
        )
    }

    @Test
    fun 登录页返回回到底层而不是退出应用() {
        assertEquals(SecondaryLayer.BASE, SecondaryBackContract.backTarget(SecondaryLayer.LOGIN))
    }

    @Test
    fun 我的二级页返回回到主壳_三级页回到二级页() {
        assertEquals(SecondaryLayer.BASE, SecondaryBackContract.backTarget(SecondaryLayer.ME_SUB))
        assertEquals(SecondaryLayer.ME_SUB, SecondaryBackContract.backTarget(SecondaryLayer.ME_SUB2))
    }

    @Test
    fun 先锋面板与全屏教务页都退得回来() {
        assertEquals(SecondaryLayer.BASE, SecondaryBackContract.backTarget(SecondaryLayer.PIONEER))
        assertEquals(SecondaryLayer.BASE, SecondaryBackContract.backTarget(SecondaryLayer.FULLSCREEN_WEB))
        assertEquals(SecondaryLayer.BASE, SecondaryBackContract.backTarget(SecondaryLayer.MAP_PICKER))
    }

    @Test
    fun 层叠深度决定返回次数_而不是每次都退出应用() {
        // 课表配置 → 洞察配置 是三层：返回一次回课表配置，再返回一回到我的。
        assertEquals(1, SecondaryBackContract.popCount(SecondaryLayer.ME_SUB2))
        assertEquals(1, SecondaryBackContract.popCount(SecondaryLayer.ME_SUB))
        assertEquals(0, SecondaryBackContract.popCount(SecondaryLayer.BASE))
    }

    @Test
    fun 除主壳与首次引导外每一层都必须声明系统返回可用() {
        // 红证明的另一半：若某层被标成「不需要返回」，它就会退化成「按返回退出应用」。
        // 只有两处允许没有返回：主壳本身（返回键交给系统）与首次启动引导（必须走完）。
        val exempt = setOf(SecondaryLayer.BASE, SecondaryLayer.ONBOARD_FIRST_LAUNCH)
        for (layer in SecondaryLayer.entries.filter { it !in exempt }) {
            assertNotNull(
                "这一层缺返回路径，按系统返回会直接退出应用：" + layer,
                SecondaryBackContract.backTarget(layer),
            )
        }
        for (layer in exempt) {
            assertNull("这两层不该有返回：" + layer, SecondaryBackContract.backTarget(layer))
        }
    }

    @Test
    fun 全屏网页与地图选点必须同时有界面返回按钮() {
        // 这两层是用户最容易卡住的地方：没有顶栏返回就只能靠系统返回，
        // 而真机上系统返回常常被 WebView 自己吃掉。
        for (layer in listOf(SecondaryLayer.FULLSCREEN_WEB, SecondaryLayer.MAP_PICKER)) {
            assertTrue("缺界面返回按钮：" + layer, SecondaryBackContract.needsVisibleBack(layer))
        }
        assertTrue(SecondaryBackContract.needsVisibleBack(SecondaryLayer.ME_SUB))
        assertFalse(SecondaryBackContract.needsVisibleBack(SecondaryLayer.BASE))
    }
}
