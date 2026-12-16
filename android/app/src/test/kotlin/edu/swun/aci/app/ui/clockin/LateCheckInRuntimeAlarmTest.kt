package edu.swun.aci.app.ui.clockin

import edu.swun.aci.app.clockin.LateCheckInAlarmPolicy
import edu.swun.aci.app.clockin.LateCheckInAlarmPlanner
import edu.swun.aci.app.clockin.LateCheckInRuntime
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 晚打卡调度修复的 JVM 可测部分：
 * - 轮询开始前 / 收口后预排次日 21:30 的纯逻辑（开关决定排不排、排哪一刻）；
 * - SyncReport 透传精确闹钟权限降级信息；
 * - 弹层文案对未授精确闹钟权限给出诚实提示。
 */
class LateCheckInRuntimeAlarmTest {

    private fun at(hour: Int, minute: Int, day: Int = 8): LocalDateTime =
        LocalDateTime.of(2026, 12, day, hour, minute)

    @Test
    fun `开启自动值守时轮询前预排的是下一次21点30分`() {
        assertEquals(
            at(21, 30, day = 9),
            LateCheckInAlarmPolicy.nextFixedStart(enabled = true, now = at(21, 35)),
        )
        assertEquals(
            at(21, 30),
            LateCheckInAlarmPolicy.nextFixedStart(enabled = true, now = at(20, 0)),
        )
    }

    @Test
    fun `关闭自动值守时轮询收口不再预排闹钟`() {
        assertNull(LateCheckInAlarmPolicy.nextFixedStart(enabled = false, now = at(21, 35)))
    }

    @Test
    fun `SyncReport Scheduled 透传精确闹钟降级信息`() {
        val exact = LateCheckInRuntime.SyncReport.Scheduled(at(21, 30, day = 9), exactAlarmGranted = true)
        val degraded = LateCheckInRuntime.SyncReport.Scheduled(at(21, 30, day = 9), exactAlarmGranted = false)
        assertTrue(exact.exactAlarmGranted)
        assertFalse(degraded.exactAlarmGranted)
    }

    @Test
    fun `SyncReport StartedNow 透传精确闹钟降级信息`() {
        assertTrue(LateCheckInRuntime.SyncReport.StartedNow().exactAlarmGranted)
        assertFalse(LateCheckInRuntime.SyncReport.StartedNow(exactAlarmGranted = false).exactAlarmGranted)
    }

    @Test
    fun `排定文案在缺少精确闹钟权限时明确提示可能延迟`() {
        val scheduled = LateCheckInRuntime.SyncReport.Scheduled(at(21, 30, day = 9), exactAlarmGranted = true)
        val degraded = LateCheckInRuntime.SyncReport.Scheduled(at(21, 30, day = 9), exactAlarmGranted = false)

        val okText = LateCheckInSheetActions.messageFor(scheduled)
        assertTrue(okText.contains("已排定 21:30"))
        assertFalse(okText.contains("未授精确闹钟权限"))

        val degradedText = LateCheckInSheetActions.messageFor(degraded)
        assertTrue(degradedText.contains("已排定 21:30"))
        assertTrue(degradedText.contains("未授精确闹钟权限"))
        assertTrue(degradedText.contains("延迟"))
    }

    @Test
    fun `立即启动文案在缺少精确闹钟权限时明确提示明天可能延迟`() {
        val degraded = LateCheckInRuntime.SyncReport.StartedNow(exactAlarmGranted = false)
        val text = LateCheckInSheetActions.messageFor(degraded)
        assertTrue(text.contains("未授精确闹钟权限"))
    }

    @Test
    fun `BootRetry 时刻的一分钟后补打与下一次固定唤醒互不冲突`() {
        // 22:10 开机且未收工：补打 22:11，固定唤醒仍应是次日的 21:30。
        val now = at(22, 10)
        assertEquals(LocalDateTime.of(2026, 12, 8, 22, 11), now.plusMinutes(1))
        assertEquals(at(21, 30, day = 9), LateCheckInAlarmPlanner.nextFixedStartAt(now))
    }
}
