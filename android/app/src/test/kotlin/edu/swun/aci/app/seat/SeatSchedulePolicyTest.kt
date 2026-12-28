package edu.swun.aci.app.seat

import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.seat.SeatNotificationPriority
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeatSchedulePolicyTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun `下一次18点开放：18点前排今天_18点后与整点排明天`() {
        assertEquals(
            LocalDateTime.of(2026, 12, 28, 18, 0),
            SeatAlarmPlanner.nextOpenAt(LocalDateTime.of(2026, 12, 28, 17, 59, 30)),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 29, 18, 0),
            SeatAlarmPlanner.nextOpenAt(LocalDateTime.of(2026, 12, 28, 18, 0, 0)),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 29, 18, 0),
            SeatAlarmPlanner.nextOpenAt(LocalDateTime.of(2026, 12, 28, 20, 0, 0)),
        )
    }

    @Test
    fun `requestCode 位于2300段且不与既有闹钟冲突`() {
        assertEquals(2300, SeatAlarmPlanner.REQUEST_CODE_OPEN)
        assertEquals(2301, SeatAlarmPlanner.REQUEST_CODE_BOOT_RETRY)
        val existing = setOf(2001, 2002, 2100, 2101, 2150, 2200, 2201, 2202)
        assertFalse(SeatAlarmPlanner.REQUEST_CODE_OPEN in existing)
        assertFalse(SeatAlarmPlanner.REQUEST_CODE_BOOT_RETRY in existing)
        assertTrue(SeatAlarmPlanner.REQUEST_CODE_OPEN >= 2300)
        assertTrue(SeatAlarmPlanner.REQUEST_CODE_BOOT_RETRY >= 2300)
    }

    @Test
    fun `兜底任务落点与延迟：开放后1分钟`() {
        val now = LocalDateTime.of(2026, 12, 28, 17, 30, 0)
        assertEquals(LocalDateTime.of(2026, 12, 28, 18, 1), SeatSchedulePolicy.nextFallbackAt(now))
        assertEquals(31 * 60_000L, SeatSchedulePolicy.fallbackDelayMillis(now, zone))
        assertEquals(
            LocalDateTime.of(2026, 12, 29, 18, 1),
            SeatSchedulePolicy.nextFallbackAt(LocalDateTime.of(2026, 12, 28, 18, 0, 30)),
        )
    }

    @Test
    fun `窗口内未收口且未运行才补跑_关闭或已收口只排下一次`() {
        val inWindow = LocalDateTime.of(2026, 12, 28, 18, 1, 0)
        val before = LocalDateTime.of(2026, 12, 28, 17, 59, 0)
        assertEquals(
            SeatSchedulePolicy.WakeDecision.Disabled,
            SeatSchedulePolicy.decideWake(false, inWindow, running = false, settled = false),
        )
        assertEquals(
            SeatSchedulePolicy.WakeDecision.StartNow,
            SeatSchedulePolicy.decideWake(true, inWindow, running = false, settled = false),
        )
        assertEquals(
            SeatSchedulePolicy.WakeDecision.ScheduleNext,
            SeatSchedulePolicy.decideWake(true, inWindow, running = true, settled = false),
        )
        assertEquals(
            SeatSchedulePolicy.WakeDecision.ScheduleNext,
            SeatSchedulePolicy.decideWake(true, inWindow, running = false, settled = true),
        )
        assertEquals(
            SeatSchedulePolicy.WakeDecision.ScheduleNext,
            SeatSchedulePolicy.decideWake(true, before, running = false, settled = false),
        )
    }

    @Test
    fun `早到闹钟最多等120秒到18点_更早不空等`() {
        assertEquals(
            30_000L,
            SeatSchedulePolicy.waitUntilOpenMillis(LocalDateTime.of(2026, 12, 28, 17, 59, 30)),
        )
        assertEquals(
            0L,
            SeatSchedulePolicy.waitUntilOpenMillis(LocalDateTime.of(2026, 12, 28, 17, 55, 0)),
        )
        assertEquals(
            0L,
            SeatSchedulePolicy.waitUntilOpenMillis(LocalDateTime.of(2026, 12, 28, 18, 0, 0)),
        )
    }

    @Test
    fun `座位通知映射沿用既有安静与高优渠道且ID不冲突`() {
        assertEquals(
            NotificationHelper.CHANNEL_SIGN_RESULT,
            SeatNotificationMapping.channelFor(SeatNotificationPriority.QUIET_RESULT),
        )
        assertEquals(
            NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
            SeatNotificationMapping.channelFor(SeatNotificationPriority.HIGH_ALERT),
        )
        assertTrue(SeatNotificationMapping.notificationIdFor(SeatNotificationPriority.QUIET_RESULT) >= 1000)
        val seatIds = listOf(
            SeatNotificationMapping.notificationIdFor(SeatNotificationPriority.QUIET_RESULT),
            SeatNotificationMapping.notificationIdFor(SeatNotificationPriority.HIGH_ALERT),
        )
        assertEquals(2, seatIds.toSet().size)
        val existing = setOf(
            NotificationHelper.NOTIFICATION_ID_FG_SERVICE,
            NotificationHelper.NOTIFICATION_ID_SUMMARY,
            NotificationHelper.NOTIFICATION_ID_ALERT,
            NotificationHelper.NOTIFICATION_ID_SUMMARY_SILENT,
            NotificationHelper.NOTIFICATION_ID_SIGN_FAILURE,
        )
        for (id in seatIds) {
            assertFalse("座位通知 ID $id 不得占用既有固定通知 ID", id in existing)
            assertFalse("座位通知 ID $id 不得占用高优告警段 1100+", id in 1100..1199)
        }
    }
}
