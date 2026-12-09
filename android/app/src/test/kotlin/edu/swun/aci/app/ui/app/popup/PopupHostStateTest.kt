package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 宿主状态机：把「rendered 与 visible 会短暂不一致」的退场窗口写成纯逻辑。
 *
 * 重点是回归 #250 的边界：退场动画未完成时同一个对象又被 show，
 * 宿主必须回到可见，不能停在 `rendered != null && visible == false`。
 */
class PopupHostStateTest {

    private data class Item(
        override val objectId: String,
        override val variant: PopupVariant = PopupVariant.DIALOG,
        override val priority: PopupPriority = PopupPriority.NORMAL,
        val label: String = objectId,
    ) : PopupItem

    private fun state(rendered: Item?, visible: Boolean) =
        PopupHostState<Item>(rendered = rendered, visible = visible)

    @Test
    fun 首次展示渲染新请求并可见() {
        val next = PopupHostStateMachine.onCurrentChange(state(null, false), Item("a"))
        assertEquals("a", next.rendered?.objectId)
        assertTrue(next.visible)
    }

    @Test
    fun 空状态收到空变化保持空() {
        val next = PopupHostStateMachine.onCurrentChange(state(null, false), null)
        assertNull(next.rendered)
        assertFalse(next.visible)
    }

    @Test
    fun 同对象更新换上最新内容且保持可见() {
        val next = PopupHostStateMachine.onCurrentChange(
            state(Item("a"), visible = true),
            Item("a", label = "新内容"),
        )
        assertEquals("新内容", next.rendered?.label)
        assertTrue(next.visible)
    }

    @Test
    fun 退场未完成时同对象重新show必须恢复可见() {
        // 关闭后、退场动画还没走完：rendered 仍是 a，但 visible 已经是 false。
        val exiting = PopupHostStateMachine.onCurrentChange(state(Item("a"), visible = true), null)
        assertEquals("a", exiting.rendered?.objectId)
        assertFalse(exiting.visible)

        // 同一个对象在退场期间又被 show：必须回到可见，而不是只换 rendered。
        val reopened = PopupHostStateMachine.onCurrentChange(exiting, Item("a", label = "重新打开"))
        assertEquals("重新打开", reopened.rendered?.label)
        assertTrue("同对象在退场中重新 show 后必须重新可见", reopened.visible)
    }

    @Test
    fun 不同对象先隐藏旧的等退场画完() {
        val next = PopupHostStateMachine.onCurrentChange(
            state(Item("a"), visible = true),
            Item("b"),
        )
        // 旧内容还留着画退场；由宿主在退场结束后再换成 b。
        assertEquals("a", next.rendered?.objectId)
        assertFalse(next.visible)
    }

    @Test
    fun 关闭时隐藏但保留旧内容画退场() {
        val next = PopupHostStateMachine.onCurrentChange(state(Item("a"), visible = true), null)
        assertEquals("a", next.rendered?.objectId)
        assertFalse(next.visible)
    }
}
