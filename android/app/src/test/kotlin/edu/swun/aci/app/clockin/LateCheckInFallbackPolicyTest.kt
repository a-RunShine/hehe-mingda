package edu.swun.aci.app.clockin

import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 晚打卡 WorkManager 21:30 兜底的纯决策契约（JVM 单测，不依赖 Android 进程）。
 */
class LateCheckInFallbackPolicyTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(hour: Int, minute: Int, day: Int = 8): LocalDateTime =
        LocalDateTime.of(2026, 12, day, hour, minute)

    @Test
    fun `关闭开关时兜底任务只收口不补拉`() {
        assertEquals(
            LateCheckInFallbackPolicy.WakeDecision.Disabled,
            LateCheckInFallbackPolicy.decideWake(
                enabled = false,
                now = at(21, 35),
                doneToday = false,
                pollingActive = false,
            ),
        )
    }

    @Test
    fun `窗口外醒来只排下一次21点30分`() {
        for (now in listOf(at(12, 3), at(21, 29), at(23, 51), at(0, 10, day = 9))) {
            assertEquals(
                "now=$now",
                LateCheckInFallbackPolicy.WakeDecision.ScheduleNext,
                LateCheckInFallbackPolicy.decideWake(
                    enabled = true,
                    now = now,
                    doneToday = false,
                    pollingActive = false,
                ),
            )
        }
    }

    @Test
    fun `窗内未收工且未轮询时立刻补拉`() {
        for (now in listOf(at(21, 30), at(21, 35), at(23, 50))) {
            assertEquals(
                "now=$now",
                LateCheckInFallbackPolicy.WakeDecision.StartPolling,
                LateCheckInFallbackPolicy.decideWake(
                    enabled = true,
                    now = now,
                    doneToday = false,
                    pollingActive = false,
                ),
            )
        }
    }

    @Test
    fun `窗内已核验完成或正在轮询时不再重复拉起`() {
        assertEquals(
            LateCheckInFallbackPolicy.WakeDecision.ScheduleNext,
            LateCheckInFallbackPolicy.decideWake(
                enabled = true,
                now = at(21, 35),
                doneToday = true,
                pollingActive = false,
            ),
        )
        assertEquals(
            LateCheckInFallbackPolicy.WakeDecision.ScheduleNext,
            LateCheckInFallbackPolicy.decideWake(
                enabled = true,
                now = at(21, 35),
                doneToday = false,
                pollingActive = true,
            ),
        )
    }

    @Test
    fun `兜底任务对齐下一次21点30分`() {
        assertEquals(at(21, 30), LateCheckInFallbackPolicy.nextFallbackAt(at(20, 0)))
        assertEquals(at(21, 30, day = 9), LateCheckInFallbackPolicy.nextFallbackAt(at(21, 30)))
        assertEquals(at(21, 30, day = 9), LateCheckInFallbackPolicy.nextFallbackAt(at(23, 51)))

        val delay = Duration.ofMillis(
            LateCheckInFallbackPolicy.fallbackDelayMillis(at(20, 0), zone),
        )
        assertEquals(Duration.ofMinutes(90), delay)
        val afterStart = Duration.ofMillis(
            LateCheckInFallbackPolicy.fallbackDelayMillis(at(21, 30), zone),
        )
        assertEquals(Duration.ofHours(24), afterStart)
    }

    @Test
    fun `开启成对排闹钟与兜底_关闭成对撤两者`() {
        val enabled = LateCheckInFallbackPolicy.planScheduling(enabled = true)
        assertTrue(enabled.scheduleFixedAlarm)
        assertTrue(enabled.enqueueFallbackWork)
        assertFalse(enabled.cancelFixedAlarm)
        assertFalse(enabled.cancelFallbackWork)

        val disabled = LateCheckInFallbackPolicy.planScheduling(enabled = false)
        assertFalse(disabled.scheduleFixedAlarm)
        assertFalse(disabled.enqueueFallbackWork)
        assertTrue(disabled.cancelFixedAlarm)
        assertTrue(disabled.cancelFallbackWork)
    }

    @Test
    fun `晚打卡兜底任务使用独立唯一任务名_不与早间同步共用`() {
        assertEquals("swun-aci-late-clockin-fallback", LateCheckInFallbackPolicy.UNIQUE_WORK_NAME)
        assertFalse(LateCheckInFallbackPolicy.UNIQUE_WORK_NAME.contains("morning-sync"))
    }
}
