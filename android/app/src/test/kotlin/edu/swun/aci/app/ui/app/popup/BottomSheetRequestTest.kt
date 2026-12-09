package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底部弹层请求模型：变体标识、默认优先级 / 入口，以及排队用的对象标识。
 * 绘制与手势不在这里测，避免把 JVM 单测拖进 Compose。
 */
class BottomSheetRequestTest {

    private fun request(objectId: String = "archive") = BottomSheetRequest(
        objectId = objectId,
        title = "课程档案",
        content = {},
    )

    @Test
    fun 请求的变体固定为底部弹层() {
        assertEquals(PopupVariant.BOTTOM_SHEET, request().variant)
    }

    @Test
    fun 地图这类画布内容可以要求铺满剩余高度() {
        val map = BottomSheetRequest(
            objectId = "map-picker:BX-310",
            title = "选所在楼栋",
            contentFillsHeight = true,
            content = {},
        )
        assertEquals(true, map.contentFillsHeight)
    }

    @Test
    fun 同对象标识就地更新不新增排队() {
        assertEquals("archive", request().objectId)
        // 同一门课的档案重新打开时仍是同一个对象，队列交给 PopupQueue 原地更新。
        val next = PopupQueue.show(
            PopupQueueState(current = request("a")),
            request("a"),
        )
        assertTrue(next.waiting.isEmpty())
    }
}
