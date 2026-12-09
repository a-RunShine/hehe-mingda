package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全屏页请求模型与返回键策略：登录、首次引导共用同一个变体，差别只在能不能退出。
 *
 * 「同步中返回键不退出」是这张票最容易回退的一条：它既不是页面自己处理，
 * 也不是宿主写死，而是 [FullScreenBackPolicy] 的纯函数决定，这里逐条钉住。
 */
class FullScreenRequestTest {

    private fun request(
        objectId: String = "login",
        onClose: (() -> Unit)? = { },
        busy: Boolean = false,
    ) = FullScreenRequest(
        objectId = objectId,
        title = "登录",
        onClose = onClose,
        busy = busy,
    )

    @Test
    fun 全屏页请求的变体是FULL_SCREEN且默认普通优先级() {
        val request = request()
        assertEquals(PopupVariant.FULL_SCREEN, request.variant)
        assertEquals(PopupPriority.NORMAL, request.priority)
        assertEquals(PopupEntry.PROGRAMMATIC, request.entry)
        assertNull(request.trigger)
    }

    @Test
    fun 页面有明确关闭且流程空闲时返回键退出() {
        assertEquals(FullScreenBack.CLOSE, request(busy = false).backAction)
    }

    @Test
    fun 流程必须走完时返回键吞掉() {
        assertEquals(FullScreenBack.BLOCK, request(onClose = null).backAction)
    }

    @Test
    fun 登录同步中即使页面可关闭返回键也不退出() {
        assertEquals(FullScreenBack.BLOCK, request(onClose = { }, busy = true).backAction)
    }

    @Test
    fun 返回键策略的判据只有两条() {
        assertEquals(FullScreenBack.CLOSE, FullScreenBackPolicy.resolve(canClose = true, busy = false))
        assertEquals(FullScreenBack.BLOCK, FullScreenBackPolicy.resolve(canClose = false, busy = false))
        assertEquals(FullScreenBack.BLOCK, FullScreenBackPolicy.resolve(canClose = true, busy = true))
        assertEquals(FullScreenBack.BLOCK, FullScreenBackPolicy.resolve(canClose = false, busy = true))
    }

    @Test
    fun 退场窗口里同一对象才允许关闭动作() {
        assertTrue(request("login").acceptsActionFrom(request("login")))
        assertFalse(request("login").acceptsActionFrom(request("onboard")))
        assertFalse(request("login").acceptsActionFrom(null))
    }

    @Test
    fun 全屏页控制器只让允许退出的当前页关闭() {
        val controller = PopupController()
        var closed = 0
        val opens = request("login", onClose = { closed++ })
        controller.show(opens)

        assertTrue(controller.dispatchFullScreenClose(opens))
        assertEquals(1, closed)
        assertNull(controller.current)

        // 退场窗口里的旧页面再按一次：队列已空，动作必须丢弃。
        assertFalse(controller.dispatchFullScreenClose(opens))
        assertEquals(1, closed)
    }

    @Test
    fun 同步中的全屏页控制器拒绝关闭() {
        val controller = PopupController()
        var closed = 0
        val busy = request("login", onClose = { closed++ }, busy = true)
        controller.show(busy)

        assertFalse(controller.dispatchFullScreenClose(busy))
        assertEquals(0, closed)
        assertEquals("login", controller.current?.objectId)
    }
}
