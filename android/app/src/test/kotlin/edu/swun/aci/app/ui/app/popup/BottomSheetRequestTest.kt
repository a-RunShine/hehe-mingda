package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    @Test fun standardChromeDoesNotChangeForAnyScreenOrMap() {
        assertEquals(BottomSheetStyle.STANDARD, request().style)
        for ((width, height) in listOf(320 to 568, 390 to 844, 1000 to 1000)) {
            for (fillsHeight in listOf(false, true)) {
                val chrome = BottomSheetChrome.resolve(request().style, width, height, fillsHeight)
                assertFalse(chrome.compact)
                assertEquals(PopupTokens.BottomSheetCorner, chrome.corner)
                assertEquals(PopupTokens.BottomSheetHorizontalPadding, chrome.horizontalPadding)
                assertEquals(20.dp, chrome.bottomPadding)
                assertEquals(0.dp, chrome.headerGap)
                assertEquals(12.dp, chrome.actionsGap)
                assertEquals(PopupTokens.BottomSheetMaxHeightFraction, chrome.maxHeightFraction, 0f)
                assertEquals(null, chrome.maxHeight)
            }
        }
    }

    @Test fun onlyExplicitSeatStyleChangesChromeAndAdaptiveGutters() {
        val seat = request().copy(style = BottomSheetStyle.SEAT_PROTOTYPE)
        val normal = BottomSheetChrome.resolve(seat.style, 390, 844, false)
        val small = BottomSheetChrome.resolve(seat.style, 320, 568, false)
        val short = BottomSheetChrome.resolve(seat.style, 390, 640, false)
        val map = BottomSheetChrome.resolve(seat.style, 390, 844, true)
        assertTrue(normal.compact)
        assertEquals(18.dp, normal.horizontalPadding)
        assertEquals(14.dp, small.horizontalPadding)
        assertEquals(14.dp, short.horizontalPadding)
        assertEquals(26.dp, normal.corner)
        assertEquals(600.dp, normal.maxHeight)
        assertEquals(690.dp, map.maxHeight)
        assertEquals(.9f, normal.maxHeightFraction, 0f)
        assertEquals(.94f, map.maxHeightFraction, 0f)
        assertEquals(PopupVariant.BOTTOM_SHEET, seat.variant)
    }
}
