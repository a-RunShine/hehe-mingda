package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 轻提示的消息 / 动作 / 时长规则。
 *
 * 轻提示不排队、不抢模态，唯一的跨消息风险是「旧计时器关掉新提示」与
 * 「旧提示的动作被重复执行」—— 这两条都在这里钉住。
 */
class SnackbarControllerTest {

    @Test
    fun 默认时长是三秒() {
        assertEquals(3000, SnackbarPolicy.DefaultDurationMs)
        val message = SnackbarMessage(id = 1, text = "已保存")
        assertEquals(3000, SnackbarPolicy.durationMs(message))
    }

    @Test
    fun 调用方可以覆盖时长() {
        val message = SnackbarMessage(id = 1, text = "已保存", durationMs = 5000)
        assertEquals(5000, SnackbarPolicy.durationMs(message))
    }

    @Test
    fun 非正时长退回默认值而不是立刻消失() {
        assertEquals(3000, SnackbarPolicy.durationMs(SnackbarMessage(1, "x", durationMs = 0)))
        assertEquals(3000, SnackbarPolicy.durationMs(SnackbarMessage(1, "x", durationMs = -1)))
    }

    @Test
    fun show依次产生不同id并替换当前提示() {
        val controller = SnackbarController()
        val first = controller.show("正在保存…")
        val second = controller.show("已保存")

        assertTrue(second.id > first.id)
        assertEquals("已保存", controller.current?.text)
        assertEquals(second.id, controller.current?.id)
    }

    @Test
    fun 新提示替换旧提示时旧计时器不能关掉新提示() {
        val controller = SnackbarController()
        val first = controller.show("正在保存…")
        controller.show("已保存")

        // 旧提示的自动消失计时器晚到：它只能关掉自己那条。
        controller.dismiss(first.id)
        assertEquals("已保存", controller.current?.text)

        controller.dismiss(controller.current?.id)
        assertNull(controller.current)
    }

    @Test
    fun 不指定id时无条件关闭() {
        val controller = SnackbarController()
        controller.show("已保存")
        controller.dismiss()
        assertNull(controller.current)
        // 重复关闭不越界。
        controller.dismiss()
        assertNull(controller.current)
    }

    @Test
    fun 动作只在仍是当前那条时执行一次() {
        val controller = SnackbarController()
        var actions = 0
        val message = controller.show(
            text = "已撤销",
            actionLabel = "撤销",
            onAction = { actions++ },
        )

        assertTrue(controller.performAction(message.id))
        assertEquals(1, actions)
        assertNull(controller.current)

        // 旧提示的按钮再次被点到：已经不是当前这条，动作丢弃。
        assertFalse(controller.performAction(message.id))
        assertEquals(1, actions)
    }

    @Test
    fun 旧提示的动作在新提示出现后被丢弃() {
        val controller = SnackbarController()
        var actions = 0
        val first = controller.show("已删除", actionLabel = "撤销", onAction = { actions++ })
        controller.show("已保存")

        assertFalse(controller.performAction(first.id))
        assertEquals(0, actions)
        assertEquals("已保存", controller.current?.text)
    }

    @Test
    fun 没有动作的提示也能正常关闭() {
        val controller = SnackbarController()
        val message = controller.show("已保存")
        assertNull(message.actionLabel)
        assertTrue(controller.performAction(message.id))
        assertNull(controller.current)
    }

    @Test
    fun 轻提示复用弹窗的圆角与边距令牌() {
        assertEquals(PopupTokens.DialogCorner, SnackbarTokens.Corner)
        assertEquals(PopupTokens.SideMargin, SnackbarTokens.SideMargin)
        assertEquals(PopupTokens.MaxContentWidth, SnackbarTokens.MaxWidth)
    }
}
