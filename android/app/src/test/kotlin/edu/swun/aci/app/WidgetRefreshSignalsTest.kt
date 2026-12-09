package edu.swun.aci.app

import edu.swun.aci.app.widget.WidgetRefreshSignals
import edu.swun.aci.app.widget.dispatchWidgetRefresh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 签到成功和自动值守开关必须立刻刷新桌面。
 *
 * 心跳原因不在这张表里：如果什么原因都立刻刷新，最后一条会红；
 * 如果什么都不刷新，前几条会红。
 */
class WidgetRefreshSignalsTest {

    @Test
    fun `签到成功、开关、同步和退出登录都会立刻刷新`() {
        val reasons = listOf(
            WidgetRefreshSignals.SIGN_COMPLETED,
            WidgetRefreshSignals.DUTY_TOGGLED,
            WidgetRefreshSignals.SCHEDULE_SYNCED,
            WidgetRefreshSignals.SESSION_CLEARED,
        )
        val called = ArrayList<String>()
        for (reason in reasons) {
            dispatchWidgetRefresh(reason) { called.add(it) }
        }
        assertEquals(reasons, called)
    }

    @Test
    fun `心跳不是即时刷新的原因`() {
        val called = ArrayList<String>()
        dispatchWidgetRefresh("heartbeat") { called.add(it) }
        assertTrue(called.isEmpty())
        assertTrue(WidgetRefreshSignals.requiresImmediateRefresh(WidgetRefreshSignals.SIGN_COMPLETED))
        assertTrue(!WidgetRefreshSignals.requiresImmediateRefresh("heartbeat"))
    }

    @Test
    fun `服务端已签写入本地后也要立刻刷新桌面`() {
        assertEquals(
            WidgetRefreshSignals.SIGN_COMPLETED,
            WidgetRefreshSignals.refreshReasonAfterWindowStep(
                locallySigned = false,
                serverSignedGrew = true,
            ),
        )
        assertEquals(
            WidgetRefreshSignals.SIGN_COMPLETED,
            WidgetRefreshSignals.refreshReasonAfterWindowStep(
                locallySigned = true,
                serverSignedGrew = false,
            ),
        )
        assertEquals(
            null,
            WidgetRefreshSignals.refreshReasonAfterWindowStep(
                locallySigned = false,
                serverSignedGrew = false,
            ),
        )
    }
}
