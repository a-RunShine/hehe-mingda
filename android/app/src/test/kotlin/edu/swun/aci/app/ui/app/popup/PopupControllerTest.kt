package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 控制器只是排队状态机的薄封装：这里钉住对外三个动作的语义与返回值，
 * 排队细节由 [PopupQueueTest] 覆盖。
 */
class PopupControllerTest {

    private fun dialog(
        objectId: String,
        label: String = objectId,
        onConfirm: () -> Unit = {},
        onCancel: () -> Unit = {},
    ) = DialogRequest(
        objectId = objectId,
        title = label,
        confirmLabel = "好",
        onConfirm = onConfirm,
        onCancel = onCancel,
    )

    @Test
    fun show依次展示并排队() {
        val controller = PopupController()
        controller.show(dialog("a"))
        controller.show(dialog("b"))
        assertEquals("a", controller.current?.objectId)
        assertEquals(listOf("b"), controller.queueState.waiting.map { it.objectId })
    }

    @Test
    fun 同一对象更新返回true且不新增窗口() {
        val controller = PopupController()
        controller.show(dialog("a"))
        val updated = controller.updateSameObject(dialog("a", label = "新标题"))
        assertTrue(updated)
        assertEquals("新标题", (controller.current as DialogRequest).title)
        assertTrue(controller.queueState.waiting.isEmpty())
    }

    @Test
    fun 更新不在队列里的对象返回false且不凭空弹窗() {
        val controller = PopupController()
        controller.show(dialog("a"))
        assertFalse(controller.updateSameObject(dialog("missing")))
        assertEquals("a", controller.current?.objectId)
        assertNull(controller.queueState.waiting.firstOrNull { it.objectId == "missing" })
    }

    @Test
    fun dismiss推进下一条并在空队列上保持不变() {
        val controller = PopupController()
        controller.show(dialog("a"))
        controller.show(dialog("b"))
        controller.dismiss()
        assertEquals("b", controller.current?.objectId)
        controller.dismiss()
        assertNull(controller.current)
        controller.dismiss()
        assertTrue(controller.queueState.isEmpty)
    }

    @Test
    fun 对话框请求的变体与默认优先级() {
        val request = dialog("a")
        assertEquals(PopupVariant.DIALOG, request.variant)
        assertEquals(PopupPriority.NORMAL, request.priority)
        assertEquals("a", request.objectId)
    }

    /**
     * 只有「取消」一个动作的选择框（课程类型、设置项选值）不硬造确认按钮：
     * `confirmLabel = null`，关闭只走取消路径。
     */
    @Test
    fun 只有取消动作的请求也能正常关闭() {
        val controller = PopupController()
        var cancelled = 0
        val request = DialogRequest(
            objectId = "pick",
            title = "课程类型",
            dismissLabel = "取消",
            onConfirm = {},
            onCancel = { cancelled++ },
        )
        assertNull(request.confirmLabel)
        controller.show(request)
        assertTrue(controller.dispatchAction(request, confirm = false))
        assertEquals(1, cancelled)
        assertNull(controller.current)
    }

    // ---------------------------------------------------------- 退场期间的重复动作

    @Test
    fun 一次动作只执行一次_退场期间重复点击被丢弃() {
        val controller = PopupController()
        var confirmed = 0
        val request = dialog("a", onConfirm = { confirmed++ })
        controller.show(request)

        assertTrue(controller.dispatchAction(request, confirm = true))
        assertEquals(1, confirmed)
        assertNull(controller.current)

        // 旧窗口还在退场，用户又点了一次：队列已空，动作必须丢弃。
        assertFalse(controller.dispatchAction(request, confirm = true))
        assertEquals(1, confirmed)
    }

    @Test
    fun 队列推进到别的对象后旧窗口的动作被丢弃() {
        val controller = PopupController()
        var cancelled = 0
        val first = dialog("a", onCancel = { cancelled++ })
        controller.show(first)
        controller.show(dialog("b"))

        controller.dismiss() // a 退场，b 成为当前
        assertEquals("b", controller.current?.objectId)

        // a 的旧窗口还在画，但它已经不是当前请求。
        assertFalse(controller.dispatchAction(first, confirm = false))
        assertEquals(0, cancelled)
        assertEquals("b", controller.current?.objectId)
    }

    // ---------------------------------------------------------- 底部弹层的关闭

    private fun sheet(
        objectId: String,
        onDismiss: () -> Unit = {},
    ) = BottomSheetRequest(
        objectId = objectId,
        title = objectId,
        content = {},
        onDismiss = onDismiss,
    )

    @Test
    fun 底层的遮罩返回叉与下滑共用一个关闭动作_只执行一次() {
        val controller = PopupController()
        var dismissed = 0
        val request = sheet("archive", onDismiss = { dismissed++ })
        controller.show(request)

        assertTrue(controller.dispatchDismiss(request))
        assertEquals(1, dismissed)
        assertNull(controller.current)

        // 退场动画里又点了一次遮罩 / 返回键：队列已空，动作必须丢弃。
        assertFalse(controller.dispatchDismiss(request))
        assertEquals(1, dismissed)
    }

    @Test
    fun 队列推进到别的对象后旧弹层的关闭动作被丢弃() {
        val controller = PopupController()
        var dismissed = 0
        val first = sheet("archive", onDismiss = { dismissed++ })
        controller.show(first)
        controller.show(sheet("another"))
        controller.dismiss() // archive 退场，another 成为当前

        assertFalse(controller.dispatchDismiss(first))
        assertEquals(0, dismissed)
        assertEquals("another", controller.current?.objectId)
    }

    @Test
    fun 对话框请求不能用底部弹层的关闭入口() {
        val controller = PopupController()
        controller.show(dialog("a"))
        assertFalse(controller.dispatchDismiss(sheet("a")))
        assertEquals("a", controller.current?.objectId)
    }

    @Test
    fun 退场中同对象重新show后执行最新回调且保持可操作() {
        val controller = PopupController()
        var oldCallback = 0
        var newCallback = 0
        val first = dialog("logout", onConfirm = { oldCallback++ })
        controller.show(first)
        controller.dismiss() // 旧窗口开始退场，队列为空

        // 同一个对象在退场期间又被 show，带一份新的回调。
        val second = dialog("logout", onConfirm = { newCallback++ })
        controller.show(second)

        // 旧窗口上的按钮被点：请求仍是当前对象，动作生效，但执行的是最新回调。
        assertTrue(controller.dispatchAction(first, confirm = true))
        assertEquals(0, oldCallback)
        assertEquals(1, newCallback)
        assertNull(controller.current)
    }
}
