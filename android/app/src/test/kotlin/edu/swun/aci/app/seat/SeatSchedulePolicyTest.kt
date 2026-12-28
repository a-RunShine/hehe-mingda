package edu.swun.aci.app.seat

import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.seat.AttendanceRunOutcome
import edu.swun.aci.seat.CheckInStatus
import edu.swun.aci.seat.CheckOutStatus
import edu.swun.aci.seat.ReservationSegment
import edu.swun.aci.seat.SeatAttendanceAction
import edu.swun.aci.seat.SeatAttendanceActionKind
import edu.swun.aci.seat.SeatAttendanceGroup
import edu.swun.aci.seat.SeatRooms
import edu.swun.aci.seat.SegmentStatus
import java.time.LocalDate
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
        assertEquals(2302, SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE)
        assertEquals(2303, SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE_BOOT_RETRY)
        val existing = setOf(2001, 2002, 2100, 2101, 2150, 2200, 2201, 2202)
        assertFalse(SeatAlarmPlanner.REQUEST_CODE_OPEN in existing)
        assertFalse(SeatAlarmPlanner.REQUEST_CODE_BOOT_RETRY in existing)
        assertFalse(SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE in existing)
        assertFalse(SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE_BOOT_RETRY in existing)
        assertTrue(SeatAlarmPlanner.REQUEST_CODE_OPEN >= 2300)
        assertTrue(SeatAlarmPlanner.REQUEST_CODE_BOOT_RETRY >= 2300)
        assertTrue(SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE >= 2300)
        assertTrue(SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE_BOOT_RETRY >= 2300)
        assertEquals(
            setOf(2300, 2301, 2302, 2303),
            setOf(
                SeatAlarmPlanner.REQUEST_CODE_OPEN,
                SeatAlarmPlanner.REQUEST_CODE_BOOT_RETRY,
                SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE,
                SeatAlarmPlanner.REQUEST_CODE_ATTENDANCE_BOOT_RETRY,
            ),
        )
    }

    private fun attendanceAction(
        triggerAt: LocalDateTime,
        windowEnd: LocalDateTime,
        windowOpen: Boolean = false,
    ): SeatAttendanceAction {
        val date = LocalDate.of(2026, 12, 29)
        val segment = ReservationSegment(
            date = date,
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            startMinute = 8 * 60,
            endMinute = 12 * 60,
            reserveId = "R-1",
            status = SegmentStatus.RESERVED,
        )
        val group = SeatAttendanceGroup(
            date = date,
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            startMinute = 8 * 60,
            endMinute = 12 * 60,
            segments = listOf(segment),
            checkInStatus = CheckInStatus.NOT_YET_WINDOW,
            checkOutStatus = CheckOutStatus.NOT_DUE,
        )
        return SeatAttendanceAction(
            kind = SeatAttendanceActionKind.CHECK_IN,
            group = group,
            anchorSegment = segment,
            windowStart = triggerAt,
            windowEnd = windowEnd,
            triggerAt = triggerAt,
            windowOpen = windowOpen,
        )
    }

    @Test
    fun `到点任务兜底决策：无动作取消_窗口已开才补跑_运行中只重排`() {
        val now = LocalDateTime.of(2026, 12, 29, 7, 50)
        val open = attendanceAction(
            triggerAt = LocalDateTime.of(2026, 12, 29, 7, 40),
            windowEnd = LocalDateTime.of(2026, 12, 29, 8, 20),
            windowOpen = true,
        )
        val future = attendanceAction(
            triggerAt = LocalDateTime.of(2026, 12, 29, 11, 40),
            windowEnd = LocalDateTime.of(2026, 12, 29, 12, 20),
        )
        assertEquals(
            SeatAttendanceSchedulePolicy.WakeDecision.NoAction,
            SeatAttendanceSchedulePolicy.decideWake(now, null, running = false),
        )
        assertEquals(
            SeatAttendanceSchedulePolicy.WakeDecision.StartNow,
            SeatAttendanceSchedulePolicy.decideWake(now, open, running = false),
        )
        assertEquals(
            SeatAttendanceSchedulePolicy.WakeDecision.ScheduleNext,
            SeatAttendanceSchedulePolicy.decideWake(now, open, running = true),
        )
        assertEquals(
            SeatAttendanceSchedulePolicy.WakeDecision.ScheduleNext,
            SeatAttendanceSchedulePolicy.decideWake(now, future, running = false),
        )
    }

    @Test
    fun `到点任务兜底落点为触发后1分钟且不超过窗口结束`() {
        val now = LocalDateTime.of(2026, 12, 29, 7, 30)
        val future = attendanceAction(
            triggerAt = LocalDateTime.of(2026, 12, 29, 7, 40),
            windowEnd = LocalDateTime.of(2026, 12, 29, 8, 20),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 29, 7, 41),
            SeatAttendanceSchedulePolicy.fallbackAt(now, future),
        )
        assertEquals(
            11 * 60_000L,
            SeatAttendanceSchedulePolicy.fallbackDelayMillis(now, future, zone),
        )

        val openNearEnd = attendanceAction(
            triggerAt = now,
            windowEnd = LocalDateTime.of(2026, 12, 29, 7, 30, 20),
            windowOpen = true,
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 29, 7, 30, 20),
            SeatAttendanceSchedulePolicy.fallbackAt(now, openNearEnd),
        )
        assertEquals(
            LocalDateTime.of(2026, 12, 29, 7, 31),
            SeatAttendanceSchedulePolicy.fallbackAt(now, attendanceAction(
                triggerAt = now,
                windowEnd = LocalDateTime.of(2026, 12, 29, 8, 20),
                windowOpen = true,
            )),
        )
    }

    @Test
    fun `到点推进结果的描述文案覆盖成功_重试_待核验_失败与错过`() {
        val segment = ReservationSegment(
            date = LocalDate.of(2026, 12, 29),
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            startMinute = 8 * 60,
            endMinute = 12 * 60,
            reserveId = "R-1",
            status = SegmentStatus.RESERVED,
        )
        val idle = SeatRuntime.describeAttendanceOutcome(
            AttendanceRunOutcome.Idle("没有到点的签到或签退任务"),
        )
        assertTrue(idle.contains("没有到点"))

        val retry = SeatRuntime.describeAttendanceOutcome(
            AttendanceRunOutcome.RetryLater(LocalDateTime.of(2026, 12, 29, 7, 41), "未到时间"),
        )
        assertTrue(retry.contains("稍后重试"))
        assertTrue(retry.contains("07:41"))

        val checkedIn = SeatRuntime.describeAttendanceOutcome(AttendanceRunOutcome.CheckedIn(segment))
        assertTrue(checkedIn.contains("已签到"))
        val checkedOut = SeatRuntime.describeAttendanceOutcome(AttendanceRunOutcome.CheckedOut(segment))
        assertTrue(checkedOut.contains("已签退"))

        val unverified = SeatRuntime.describeAttendanceOutcome(
            AttendanceRunOutcome.Unverified(SeatAttendanceActionKind.CHECK_IN, segment, "核验未确认"),
        )
        assertTrue(unverified.contains("待核验"))
        val failed = SeatRuntime.describeAttendanceOutcome(
            AttendanceRunOutcome.Failed(SeatAttendanceActionKind.CHECK_OUT, segment, "预约已取消"),
        )
        assertTrue(failed.contains("签退失败"))
        val missed = SeatRuntime.describeAttendanceOutcome(
            AttendanceRunOutcome.Missed(SeatAttendanceActionKind.CHECK_IN, segment, "已错过窗口"),
        )
        assertTrue(missed.contains("已错过签到"))
        val needsHuman = SeatRuntime.describeAttendanceOutcome(AttendanceRunOutcome.NeedsHuman("重新登录"))
        assertTrue(needsHuman.contains("需要人工处理"))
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
