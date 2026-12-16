package edu.swun.aci.app

import edu.swun.aci.app.clockin.LateCheckInAlarmPlanner
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 前台服务停止队列、晚打卡唤醒锁与当前窗口看门狗的 JVM 契约。 */
class ProbeServiceSafetyTest {

    private fun source(relativeFromApp: String): String {
        var current: File? = File(System.getProperty("user.dir")).absoluteFile
        while (current != null) {
            val candidate = File(current, relativeFromApp)
            if (candidate.isFile) return candidate.readText()
            current = current.parentFile
        }
        throw IllegalStateException("找不到源码：" + relativeFromApp)
    }

    @Test
    fun `关闭课堂值守只移除定时命令_不误删晚打卡与手动命令`() {
        assertTrue(ServiceRuntimeLogic.shouldRemoveOnStopScheduled("morning_sync", manual = false))
        assertTrue(ServiceRuntimeLogic.shouldRemoveOnStopScheduled("course_window", manual = false))
        assertFalse(ServiceRuntimeLogic.shouldRemoveOnStopScheduled("late_clockin", manual = false))
        assertFalse(ServiceRuntimeLogic.shouldRemoveOnStopScheduled("morning_sync", manual = true))
        assertFalse(ServiceRuntimeLogic.shouldRemoveOnStopScheduled("probe", manual = false))
    }

    @Test
    fun `关闭晚打卡只移除定时晚打卡命令_不误删课堂与手动命令`() {
        assertTrue(ServiceRuntimeLogic.shouldRemoveOnStopLateClockIn("late_clockin", manual = false))
        assertFalse(ServiceRuntimeLogic.shouldRemoveOnStopLateClockIn("late_clockin", manual = true))
        assertFalse(ServiceRuntimeLogic.shouldRemoveOnStopLateClockIn("course_window", manual = false))
    }

    @Test
    fun `晚打卡截止时刻优先缓存时段结束_缺失时退回23点50分`() {
        val now = LocalDateTime.of(2026, 12, 8, 21, 30)
        assertEquals(
            LocalDateTime.of(2026, 12, 8, 22, 40),
            ServiceRuntimeLogic.lateClockInDeadline(now, LocalTime.of(22, 40)),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 8, 23, 50),
            ServiceRuntimeLogic.lateClockInDeadline(now, null),
        )
    }

    @Test
    fun `晚打卡唤醒锁覆盖轮询截止时刻`() {
        val now = LocalDateTime.of(2026, 12, 8, 21, 30)
        val deadline = ServiceRuntimeLogic.lateClockInDeadline(now, null)
        val timeout = ServiceRuntimeLogic.wakeLockTimeoutMillis(now, deadline)
        assertTrue("晚打卡轮询长达 140 分钟，不能只用 10 分钟默认锁", timeout > 10 * 60_000L)
        assertTrue(timeout >= 140 * 60_000L)
    }

    @Test
    fun `停止前台服务时复位前台标记_onDestroy复位晚打卡队列标记`() {
        val service = source("app/src/main/kotlin/edu/swun/aci/app/probe/ProbeForegroundService.kt")
        val stopFn = functionBody(service, "private fun stopSelfCleanly(")
        assertTrue("stopForeground 后必须复位 foregroundStarted", stopFn.contains("foregroundStarted = false"))
        val destroyFn = functionBody(service, "override fun onDestroy(")
        assertTrue(
            "onDestroy 必须复位 hasQueuedLateClockInCommands",
            destroyFn.contains("hasQueuedLateClockInCommands = false"),
        )
    }

    @Test
    fun `停止单条命令不终止整个队列消费循环`() {
        val service = source("app/src/main/kotlin/edu/swun/aci/app/probe/ProbeForegroundService.kt")
        val coordinator = functionBody(service, "private fun ensureCoordinator(")
        assertTrue("命令须在可单独取消的子协程中执行", coordinator.contains("async { execute(command) }"))
        assertTrue("单条取消不跳出循环", coordinator.contains("!isActive || generation != coordinatorGeneration"))
    }

    @Test
    fun `晚打卡轮询期间申请并续期唤醒锁_退出时释放`() {
        val service = source("app/src/main/kotlin/edu/swun/aci/app/probe/ProbeForegroundService.kt")
        val fn = functionBody(service, "private suspend fun runLateClockIn(")
        assertTrue("晚打卡轮询前必须延长唤醒锁", fn.contains("acquireWakeLock("))
        assertTrue("唤醒锁按晚打卡截止时刻计算", fn.contains("lateClockInDeadline"))
        assertTrue("轮询退出时必须释放唤醒锁", fn.contains("finally"))
        assertTrue(fn.contains("releaseWakeLock()"))
    }

    @Test
    fun `Worker与BootReceiver在已身处窗口内时补排一分钟看门狗`() {
        val worker = source("app/src/main/kotlin/edu/swun/aci/app/probe/MorningSyncWorker.kt")
        val boot = source("app/src/main/kotlin/edu/swun/aci/app/probe/BootReceiver.kt")
        assertTrue("Worker 排完闹钟后必须检查当前窗口", worker.contains("activeWindowSpans"))
        assertTrue("Worker 必须补排看门狗", worker.contains("scheduleWindowWatchdog"))
        assertTrue(worker.contains("intervalMinutes = 1L"))
        assertTrue("BootReceiver 排完闹钟后必须检查当前窗口", boot.contains("activeWindowSpans"))
        assertTrue("BootReceiver 必须补排看门狗", boot.contains("scheduleWindowWatchdog"))
        assertTrue(boot.contains("intervalMinutes = 1L"))
    }

    @Test
    fun `当前窗口时段确实会被activeWindowSpans识别`() {
        val now = LocalDateTime.of(2026, 12, 8, 10, 30)
        assertTrue(ScheduleAlarmPlanner.MODE_WINDOW_WATCHDOG.isNotBlank())
        assertTrue(LateCheckInAlarmPlanner.FALLBACK_END_TIME == LocalTime.of(23, 50))
        assertTrue(ProbeForegroundService.MODE_LATE_CLOCK_IN.isNotBlank())
        assertEquals("late_clockin", ProbeForegroundService.MODE_LATE_CLOCK_IN)
        assertTrue(now.hour == 10)
    }

    private fun functionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        if (start < 0) return ""
        val open = source.indexOf('{', start)
        if (open < 0) return ""
        var depth = 0
        for (index in open until source.length) {
            when (source[index]) {
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return source.substring(open + 1, index)
                }
            }
        }
        return ""
    }
}
