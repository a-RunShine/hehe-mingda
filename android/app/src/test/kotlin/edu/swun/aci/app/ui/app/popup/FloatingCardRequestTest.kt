package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 浮动卡片请求模型：只钉住调用方看得见的契约。
 *
 * 排队、同对象更新与关闭后推进都复用 [PopupQueue] / [PopupController]，
 * 这里再从浮动卡片这个入口走一遍，避免「对话框能排队、浮动卡片却漏了」。
 */
class FloatingCardRequestTest {

    private fun card(
        objectId: String = "sign.failure",
        title: String = "3 节课没签上",
        confirmLabel: String? = "去处理",
        confirmStyle: PopupActionStyle = PopupActionStyle.DEFAULT,
        onConfirm: () -> Unit = {},
        onDismiss: () -> Unit = {},
    ) = FloatingCardRequest(
        objectId = objectId,
        title = title,
        confirmLabel = confirmLabel,
        confirmStyle = confirmStyle,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )

    @Test
    fun 请求的变体与默认值() {
        val request = card()
        assertEquals(PopupVariant.FLOATING_CARD, request.variant)
        assertEquals(PopupPriority.NORMAL, request.priority)
        assertEquals(PopupEntry.PROGRAMMATIC, request.entry)
        assertNull(request.kicker)
        assertNull(request.subtitle)
        assertNull(request.body)
        assertNull(request.dismissLabel)
        assertNull(request.trigger)
        assertEquals("去处理", request.confirmLabel)
        assertEquals(PopupActionStyle.DEFAULT, request.confirmStyle)
    }

    @Test
    fun 动作区可以两个按钮都不画只留关闭路径() {
        val request = card(confirmLabel = null)
        assertNull(request.confirmLabel)
        assertNull(request.dismissLabel)
    }

    @Test
    fun 同一对象更新不新增窗口() {
        val controller = PopupController()
        controller.show(card(objectId = "sign.failure", title = "旧标题"))

        val updated = controller.updateSameObject(
            card(objectId = "sign.failure", title = "新标题"),
        )

        assertTrue(updated)
        assertEquals("新标题", (controller.current as FloatingCardRequest).title)
        assertTrue(controller.queueState.waiting.isEmpty())
    }

    @Test
    fun 不同对象排队且关闭后推进() {
        val controller = PopupController()
        controller.show(card(objectId = "a"))
        controller.show(card(objectId = "b"))

        assertEquals("a", controller.current?.objectId)
        assertEquals(listOf("b"), controller.queueState.waiting.map { it.objectId })

        controller.dismiss()
        assertEquals("b", controller.current?.objectId)
        controller.dismiss()
        assertNull(controller.current)
    }

    @Test
    fun 确认动作只执行一次_退场期间重复点击被丢弃() {
        val controller = PopupController()
        var confirmed = 0
        var dismissed = 0
        val request = card(
            onConfirm = { confirmed++ },
            onDismiss = { dismissed++ },
        )
        controller.show(request)

        assertTrue(controller.confirmFloatingCard(request))
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
        assertNull(controller.current)

        // 旧窗口还在退场，用户又点了一次：队列已空，动作必须丢弃。
        assertFalse(controller.confirmFloatingCard(request))
        assertEquals(1, confirmed)
    }

    @Test
    fun 关闭动作走onDismiss而不是onConfirm() {
        val controller = PopupController()
        var confirmed = 0
        var dismissed = 0
        val request = card(
            onConfirm = { confirmed++ },
            onDismiss = { dismissed++ },
        )
        controller.show(request)

        assertTrue(controller.dismissFloatingCard(request))
        assertEquals(0, confirmed)
        assertEquals(1, dismissed)
        assertNull(controller.current)
        assertFalse(controller.dismissFloatingCard(request))
        assertEquals(1, dismissed)
    }

    @Test
    fun 次按钮有第二动作时执行它而不是关闭() {
        val controller = PopupController()
        var secondary = 0
        var dismissed = 0
        val request = card(
            onDismiss = { dismissed++ },
        ).copy(onSecondary = { secondary++ })
        controller.show(request)

        assertTrue(controller.secondaryFloatingCard(request))
        assertEquals(1, secondary)
        assertEquals(0, dismissed)
        assertNull(controller.current)
    }

    @Test
    fun 次按钮没有第二动作时等同关闭() {
        val controller = PopupController()
        var dismissed = 0
        val request = card(onDismiss = { dismissed++ })
        controller.show(request)

        assertTrue(controller.secondaryFloatingCard(request))
        assertEquals(1, dismissed)
        assertNull(controller.current)
    }

    @Test
    fun 有第二动作时关闭按钮仍只关闭不触发动作() {
        val controller = PopupController()
        var secondary = 0
        var dismissed = 0
        val request = card(onDismiss = { dismissed++ })
            .copy(onSecondary = { secondary++ })
        controller.show(request)

        assertTrue(controller.dismissFloatingCard(request))
        assertEquals(0, secondary)
        assertEquals(1, dismissed)
        assertNull(controller.current)
    }

    @Test
    fun 队列推进到别的对象后旧卡动作被丢弃() {
        val controller = PopupController()
        var confirmed = 0
        val first = card(objectId = "a", onConfirm = { confirmed++ })
        controller.show(first)
        controller.show(card(objectId = "b"))

        controller.dismiss() // a 退场，b 成为当前
        assertEquals("b", controller.current?.objectId)

        assertFalse(controller.confirmFloatingCard(first))
        assertEquals(0, confirmed)
        assertEquals("b", controller.current?.objectId)
    }
}
