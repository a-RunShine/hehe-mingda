package edu.swun.aci.app.ui.app.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 引导收起时的事件语义：只有真正完成才记 `guide_done`。
 *
 * 守的是验收脚本 `guide_duty_on` 的判据：它把 `guide_done step=DUTY` 当作「打开
 * 开关后引导完成」的证据。如果「跳过最后一步」也记同一个事件，这条断言就无法区分
 * 「真的完成」与「跳过收尾」。
 */
class GuideEventsTest {

    @Test
    fun 继续走完最后一步记完成() {
        assertEquals(GuideEvents.DONE, GuideEvents.closeEvent(GuideEvents.Close.CONTINUE))
    }

    @Test
    fun 跳过导致收起只记收起不记完成() {
        val event = GuideEvents.closeEvent(GuideEvents.Close.SKIP)
        assertEquals(GuideEvents.CLOSED, event)
        assertNotEquals(GuideEvents.DONE, event)
    }

    @Test
    fun 重播走到尽头也只是收起() {
        assertEquals(GuideEvents.CLOSED, GuideEvents.closeEvent(GuideEvents.Close.REPLAY))
    }
}
