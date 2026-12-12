package edu.swun.aci.app

import edu.swun.aci.app.clockin.LateCheckInAlarmPlanner
import edu.swun.aci.app.data.WindowRuntimeState
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import edu.swun.aci.app.probe.ServiceRuntimeLogic.WatchdogDecision
import edu.swun.aci.app.widget.WidgetAlarmCodes
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.WindowSpan
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #342 复现与回归测试：
 *  1. 窗口中途服务停止后由周期性看门狗恢复；
 *  2. 辅助命令（自动重登 / 探活）完成后仍在窗内时自动拉起窗口；
 *  3. 07:30 早间同步漏跑检测与看门狗闹钟号段隔离（不碰晚打卡）。
 */
class DutyWatchdogTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val wake = LocalDateTime.of(2026, 12, 8, 8, 10)
    private val stop = LocalDateTime.of(2026, 12, 8, 12, 5)
    private val span = WindowSpan(wakeAt = wake, stopAt = stop, courses = emptyList())
    private val snapshot = DailyScheduleSnapshot(
        date = LocalDate.of(2026, 12, 8),
        term = "2026-2027-1",
        week = 15,
        todayCourses = emptyList(),
        spans = listOf(span),
    )

    @Test
    fun `mid-window service stop has watchdog mode to recover active window`() {
        val planned = ScheduleAlarmPlanner.planWindowAlarms(
            spans = listOf(span),
            week = 15,
            now = LocalDateTime.of(2026, 12, 8, 9, 25),
            zoneId = zone,
        )
        assertTrue(planned.isEmpty())
        assertNotNull(
            "窗口中途停服后必须有 window_watchdog 模式负责心跳过期自愈",
            ServiceRuntimeLogic.ServiceMode.fromWire("window_watchdog"),
        )
    }

    @Test
    fun `dead service or stale heartbeat inside active window restarts window`() {
        val now = LocalDateTime.of(2026, 12, 8, 9, 30)
        val decisionWhenDead = ServiceRuntimeLogic.evaluateWindowWatchdog(
            dutyEnabled = true,
            snapshot = snapshot,
            now = now,
            nowEpochMillis = 1_000_000L,
            pollIntervalMillis = 30_000L,
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                lastHeartbeatEpochMillis = 990_000L,
                plannedSpanKey = span.spanKey,
            ),
            isServiceLiveInProcess = false,
            activeServiceMode = null,
        )
        assertEquals(WatchdogDecision.RestartWindow(15, stop), decisionWhenDead)

        val decisionWhenStale = ServiceRuntimeLogic.evaluateWindowWatchdog(
            dutyEnabled = true,
            snapshot = snapshot,
            now = now,
            nowEpochMillis = 1_000_000L,
            pollIntervalMillis = 30_000L,
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                lastHeartbeatEpochMillis = 800_000L, // > 90s timeout
                plannedSpanKey = span.spanKey,
            ),
            isServiceLiveInProcess = true,
            activeServiceMode = ScheduleAlarmPlanner.MODE_COURSE_WINDOW,
        )
        assertEquals(WatchdogDecision.RestartWindow(15, stop), decisionWhenStale)
    }

    @Test
    fun `healthy active window keeps alive and reschedules watchdog`() {
        val now = LocalDateTime.of(2026, 12, 8, 9, 30)
        val decision = ServiceRuntimeLogic.evaluateWindowWatchdog(
            dutyEnabled = true,
            snapshot = snapshot,
            now = now,
            nowEpochMillis = 1_000_000L,
            pollIntervalMillis = 30_000L,
            windowRuntime = WindowRuntimeState(
                pollingActive = true,
                lastHeartbeatEpochMillis = 990_000L,
                plannedSpanKey = span.spanKey,
            ),
            isServiceLiveInProcess = true,
            activeServiceMode = ScheduleAlarmPlanner.MODE_COURSE_WINDOW,
        )
        assertEquals(WatchdogDecision.KeepAliveAndReschedule(15, stop), decision)
    }

    @Test
    fun `expired window or disabled duty cancels watchdog`() {
        val afterStop = ServiceRuntimeLogic.evaluateWindowWatchdog(
            dutyEnabled = true,
            snapshot = snapshot,
            now = stop,
            nowEpochMillis = 1_000_000L,
            pollIntervalMillis = 30_000L,
            windowRuntime = WindowRuntimeState(),
            isServiceLiveInProcess = false,
            activeServiceMode = null,
        )
        assertTrue(afterStop is WatchdogDecision.CancelAndStop)

        val disabled = ServiceRuntimeLogic.evaluateWindowWatchdog(
            dutyEnabled = false,
            snapshot = snapshot,
            now = LocalDateTime.of(2026, 12, 8, 9, 30),
            nowEpochMillis = 1_000_000L,
            pollIntervalMillis = 30_000L,
            windowRuntime = WindowRuntimeState(),
            isServiceLiveInProcess = false,
            activeServiceMode = null,
        )
        assertTrue(disabled is WatchdogDecision.CancelAndStop)
    }

    @Test
    fun `nextWatchdogTriggerAt returns null at or near stopAt`() {
        assertEquals(
            LocalDateTime.of(2026, 12, 8, 9, 35),
            ScheduleAlarmPlanner.nextWatchdogTriggerAt(
                now = LocalDateTime.of(2026, 12, 8, 9, 30),
                stopAt = stop,
            ),
        )
        assertNull(
            ScheduleAlarmPlanner.nextWatchdogTriggerAt(
                now = LocalDateTime.of(2026, 12, 8, 12, 2),
                stopAt = stop,
            ),
        )
        assertNull(
            ScheduleAlarmPlanner.nextWatchdogTriggerAt(
                now = stop,
                stopAt = stop,
            ),
        )
    }

    @Test
    fun `post-relogin inside active window resumes course window unless already active`() {
        val at1101 = LocalDateTime.of(2026, 12, 8, 11, 1)
        val resumed = ServiceRuntimeLogic.findActiveWindowToResumeAfterAuxiliaryRun(
            dutyEnabled = true,
            snapshot = snapshot,
            now = at1101,
            isCourseWindowRunning = false,
            hasQueuedCourseWindow = false,
        )
        assertEquals(span, resumed)

        assertNull(
            ServiceRuntimeLogic.findActiveWindowToResumeAfterAuxiliaryRun(
                dutyEnabled = true,
                snapshot = snapshot,
                now = at1101,
                isCourseWindowRunning = true,
                hasQueuedCourseWindow = false,
            ),
        )
        assertNull(
            ServiceRuntimeLogic.findActiveWindowToResumeAfterAuxiliaryRun(
                dutyEnabled = false,
                snapshot = snapshot,
                now = at1101,
                isCourseWindowRunning = false,
                hasQueuedCourseWindow = false,
            ),
        )
    }

    @Test
    fun `missed morning sync detection triggers only when past 0730 and unsynced today`() {
        assertTrue(
            ServiceRuntimeLogic.shouldTriggerMissedMorningSync(
                dutyEnabled = true,
                syncTimeText = "07:30",
                todaySnapshotDate = null,
                lastMorningSyncDate = "2026-12-07",
                now = LocalDateTime.of(2026, 12, 8, 8, 15),
            ),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldTriggerMissedMorningSync(
                dutyEnabled = true,
                syncTimeText = "07:30",
                todaySnapshotDate = LocalDate.of(2026, 12, 8),
                lastMorningSyncDate = "2026-12-08",
                now = LocalDateTime.of(2026, 12, 8, 8, 15),
            ),
        )
        assertFalse(
            ServiceRuntimeLogic.shouldTriggerMissedMorningSync(
                dutyEnabled = true,
                syncTimeText = "07:30",
                todaySnapshotDate = null,
                lastMorningSyncDate = "2026-12-07",
                now = LocalDateTime.of(2026, 12, 8, 7, 29),
            ),
        )
    }

    @Test
    fun `watchdog requestCode does not collide with late clock-in or widget or window codes`() {
        val watchdogCode = ScheduleAlarmPlanner.REQUEST_CODE_WINDOW_WATCHDOG
        assertTrue(WidgetAlarmCodes.overlapsReserved(watchdogCode))
        assertNotEquals(LateCheckInAlarmPlanner.REQUEST_CODE_FIXED_START, watchdogCode)
        assertNotEquals(LateCheckInAlarmPlanner.REQUEST_CODE_LEGACY_DAILY_PLAN, watchdogCode)
        assertNotEquals(LateCheckInAlarmPlanner.REQUEST_CODE_BOOT_RETRY, watchdogCode)
    }
}
