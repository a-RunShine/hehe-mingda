package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 退场窗口的动作闸门：旧窗口还在画，但队列可能已经推进。
 * 只有这次请求仍是当前对象时，按钮 / 返回键才允许落到回调上。
 */
class PopupActionGateTest {

    private fun dialog(objectId: String) = DialogRequest(
        objectId = objectId,
        title = objectId,
        confirmLabel = "好",
        onConfirm = {},
    )

    private data class OtherRequest(
        override val objectId: String,
        override val variant: PopupVariant = PopupVariant.DIALOG,
        override val priority: PopupPriority = PopupPriority.NORMAL,
    ) : PopupItem

    @Test
    fun 当前仍是同一对象时允许动作() {
        assertTrue(dialog("a").acceptsActionFrom(dialog("a")))
    }

    @Test
    fun 队列推进到别的对象时拒绝动作() {
        assertFalse(dialog("a").acceptsActionFrom(dialog("b")))
        assertFalse(dialog("a").acceptsActionFrom(OtherRequest("b")))
    }

    @Test
    fun 队列已清空时拒绝动作() {
        assertFalse(dialog("a").acceptsActionFrom(null))
    }
}
