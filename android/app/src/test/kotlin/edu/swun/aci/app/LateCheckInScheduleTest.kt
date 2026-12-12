package edu.swun.aci.app

import edu.swun.aci.app.clockin.LateCheckInAlarmPlanner
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 晚打卡 21:30 固定闹钟与开关隔离的纯函数契约（ADR-0018，JVM 单测）。
 *
 * 旧的 20:30 规划唤醒与随机目标时刻已取消：只剩一条每天 21:30 的固定闹钟，
 * 加上 21:30～23:50 之间的即时补打与开机补打。
 */
class LateCheckInScheduleTest {

    private fun at(hour: Int, minute: Int, day: Int = 8): LocalDateTime =
        LocalDateTime.of(2026, 12, day, hour, minute)

    // -------------------------------------------------------------------
    // 固定 21:30 闹钟
    // -------------------------------------------------------------------

    @Test
    fun `21点30分之前排今天21点30分`() {
        assertEquals(at(21, 30), LateCheckInAlarmPlanner.nextFixedStartAt(at(20, 0)))
        assertEquals(at(21, 30), LateCheckInAlarmPlanner.nextFixedStartAt(at(0, 0)))
    }

    @Test
    fun `正好卡在21点30分00秒时排明天_口径是严格晚于`() {
        assertEquals(at(21, 30, day = 9), LateCheckInAlarmPlanner.nextFixedStartAt(at(21, 30)))
    }

    @Test
    fun `21点30分之后排明天21点30分`() {
        assertEquals(at(21, 30, day = 9), LateCheckInAlarmPlanner.nextFixedStartAt(at(22, 0)))
        assertEquals(at(21, 30, day = 9), LateCheckInAlarmPlanner.nextFixedStartAt(at(23, 51)))
    }

    @Test
    fun `跨月边界排到第二天而不是32号`() {
        val now = LocalDateTime.of(2026, 11, 30, 22, 0)
        assertEquals(
            LocalDateTime.of(2026, 12, 1, 21, 30),
            LateCheckInAlarmPlanner.nextFixedStartAt(now),
        )
    }

    @Test
    fun `固定唤醒时刻就是21点30分整`() {
        assertEquals(LocalTime.of(21, 30), LateCheckInAlarmPlanner.FIXED_START_TIME)
        assertEquals(LocalTime.of(23, 50), LateCheckInAlarmPlanner.FALLBACK_END_TIME)
    }

    // -------------------------------------------------------------------
    // 21:30～23:50 轮询窗口
    // -------------------------------------------------------------------

    @Test
    fun `轮询窗口是21点30分到23点50分的闭区间`() {
        assertFalse(LateCheckInAlarmPlanner.isInPollingWindow(LocalTime.of(21, 29)))
        assertTrue(LateCheckInAlarmPlanner.isInPollingWindow(LocalTime.of(21, 30)))
        assertTrue(LateCheckInAlarmPlanner.isInPollingWindow(LocalTime.of(22, 0)))
        assertTrue(LateCheckInAlarmPlanner.isInPollingWindow(LocalTime.of(23, 50)))
        assertFalse(LateCheckInAlarmPlanner.isInPollingWindow(LocalTime.of(23, 51)))
    }

    // -------------------------------------------------------------------
    // 开关隔离：晚打卡与课堂互不干扰
    // -------------------------------------------------------------------

    @Test
    fun `晚打卡mode不被算作课堂定时任务`() {
        assertFalse(
            ServiceRuntimeLogic.isScheduledMode(LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN),
        )
    }

    @Test
    fun `关闭课堂总开关的判定不拦截晚打卡值守`() {
        // 晚打卡有自己的独立开关：总开关关闭时跳过的是早间同步/课表窗口，看门狗同理。
        // 晚打卡命令走独立的停止路径，这里只锁定「它不是 scheduled」这一半。
        assertTrue(
            ServiceRuntimeLogic.isLateClockInMode(LateCheckInAlarmPlanner.MODE_LATE_CLOCK_IN),
        )
        assertFalse(ServiceRuntimeLogic.isLateClockInMode("course_window"))
        assertFalse(ServiceRuntimeLogic.isLateClockInMode("probe"))
    }

    @Test
    fun `窗口内打开开关立刻启动_窗口外只排闹钟`() {
        assertTrue(
            ServiceRuntimeLogic.shouldStartLateClockInNow(
                enabled = true,
                now = at(21, 35),
            ),
        )
        assertTrue(
            ServiceRuntimeLogic.shouldStartLateClockInNow(
                enabled = true,
                now = at(23, 50),
            ),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldStartLateClockInNow(
                enabled = true,
                now = at(21, 29),
            ),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldStartLateClockInNow(
                enabled = true,
                now = at(23, 51),
            ),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldStartLateClockInNow(
                enabled = false,
                now = at(21, 35),
            ),
        )
    }

    @Test
    fun `开机重排只做本地决策_窗内未收工才安排一分钟后补打`() {
        // 已收工 / 已过窗口 → 只排明天 21:30。
        assertEquals(
            ServiceRuntimeLogic.LateClockInBootAction.ScheduleNext,
            ServiceRuntimeLogic.decideLateClockInBoot(
                enabled = true,
                now = at(21, 35),
                doneToday = true,
            ),
        )
        assertEquals(
            ServiceRuntimeLogic.LateClockInBootAction.ScheduleNext,
            ServiceRuntimeLogic.decideLateClockInBoot(
                enabled = true,
                now = at(23, 55),
                doneToday = false,
            ),
        )
        // 窗内且未收工 → 1 分钟后拉起补打。
        assertEquals(
            ServiceRuntimeLogic.LateClockInBootAction.BootRetry,
            ServiceRuntimeLogic.decideLateClockInBoot(
                enabled = true,
                now = at(22, 10),
                doneToday = false,
            ),
        )
        // 开关关闭 → 什么都不排（调用方负责 cancel）。
        assertEquals(
            ServiceRuntimeLogic.LateClockInBootAction.Skip,
            ServiceRuntimeLogic.decideLateClockInBoot(
                enabled = false,
                now = at(22, 10),
                doneToday = false,
            ),
        )
    }
}
