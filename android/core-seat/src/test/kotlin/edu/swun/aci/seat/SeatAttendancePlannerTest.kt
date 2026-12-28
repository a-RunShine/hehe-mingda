package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatAttendancePlannerTest {

    private val date = LocalDate.of(2026, 12, 29)

    private fun segment(
        seat: String = "001",
        startMinute: Int = 8 * 60,
        endMinute: Int = 12 * 60,
        reserveId: String? = "R-1",
        status: SegmentStatus = SegmentStatus.RESERVED,
        day: LocalDate = date,
    ): ReservationSegment = ReservationSegment(
        date = day,
        room = SeatRooms.NAN_GUAN_2F_B,
        seat = seat,
        startMinute = startMinute,
        endMinute = endMinute,
        reserveId = reserveId,
        status = status,
    )

    private fun at(hour: Int, minute: Int, second: Int = 0, day: LocalDate = date): LocalDateTime =
        LocalDateTime.of(day, java.time.LocalTime.of(hour, minute, second))

    @Test
    fun `签到窗口边界与窗口开放后触发时刻`() {
        val segments = listOf(segment())

        val before = SeatAttendancePlanner.nextAction(segments, now = at(7, 39, 59))!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, before.kind)
        assertEquals(at(7, 40), before.windowStart)
        assertEquals(at(8, 20), before.windowEnd)
        assertEquals(at(7, 40), before.triggerAt)
        assertFalse(before.windowOpen)

        val openStart = SeatAttendancePlanner.nextAction(segments, now = at(7, 40))!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, openStart.kind)
        assertEquals(at(7, 40), openStart.triggerAt)
        assertTrue(openStart.windowOpen)

        val openInner = SeatAttendancePlanner.nextAction(segments, now = at(8, 10))!!
        assertEquals(at(8, 10), openInner.triggerAt)
        assertTrue(openInner.windowOpen)

        val openEnd = SeatAttendancePlanner.nextAction(segments, now = at(8, 20))!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, openEnd.kind)
        assertTrue(openEnd.windowOpen)

        // 签到窗口刚过：不再排签到，改为排签退（11:40 开始）
        val afterCheckIn = SeatAttendancePlanner.nextAction(segments, now = at(8, 20, 1))!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, afterCheckIn.kind)
        assertEquals(at(11, 40), afterCheckIn.windowStart)
        assertEquals(at(12, 20), afterCheckIn.windowEnd)
        assertEquals(at(11, 40), afterCheckIn.triggerAt)

        // 签退窗口结束后没有任何待执行动作
        assertNull(SeatAttendancePlanner.nextAction(segments, now = at(12, 20, 1)))
    }

    @Test
    fun `连续相邻同座段合并成一个签到组_只在组首签一次并取组尾签退`() {
        val first = segment(startMinute = 8 * 60, endMinute = 14 * 60, reserveId = "R-1")
        val second = segment(startMinute = 14 * 60, endMinute = 18 * 60, reserveId = "R-2")
        val groups = SeatAttendancePlanner.groups(listOf(first, second))
        assertEquals(1, groups.size)
        assertEquals(8 * 60, groups.single().startMinute)
        assertEquals(18 * 60, groups.single().endMinute)
        assertEquals(listOf(first, second), groups.single().segments)

        val checkIn = SeatAttendancePlanner.nextAction(listOf(first, second), now = at(7, 30))!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, checkIn.kind)
        assertEquals(at(7, 40), checkIn.windowStart)
        assertEquals(at(8, 20), checkIn.windowEnd)
        assertEquals(first, checkIn.anchorSegment)
        assertEquals("R-1", checkIn.reserveId)

        val checkOut = SeatAttendancePlanner.nextAction(listOf(first, second), now = at(17, 30))!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, checkOut.kind)
        assertEquals(at(17, 40), checkOut.windowStart)
        assertEquals(at(18, 20), checkOut.windowEnd)
        assertEquals(second, checkOut.anchorSegment)
        assertEquals("R-2", checkOut.reserveId)
    }

    @Test
    fun `非连续同座或不同座位不合并成同一组`() {
        val morning = segment(startMinute = 8 * 60, endMinute = 12 * 60, reserveId = "R-1")
        val afternoon = segment(startMinute = 14 * 60, endMinute = 18 * 60, reserveId = "R-2")
        val otherSeat = segment(seat = "002", startMinute = 8 * 60, endMinute = 12 * 60, reserveId = "R-3")
        val groups = SeatAttendancePlanner.groups(listOf(morning, afternoon, otherSeat))
        assertEquals(3, groups.size)

        // 第一组签到完成后，下一次动作是 11:40 的第一组签退（早于第二组 13:40 的签到）
        val afterFirstCheckIn = SeatAttendancePlanner.nextAction(
            listOf(morning, afternoon),
            attendance = listOf(
                SeatAttendanceRecord.of(
                    SeatAttendancePlanner.groups(listOf(morning)).single(),
                    checkInStatus = CheckInStatus.CHECKED_IN,
                ),
            ),
            now = at(8, 30),
        )!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, afterFirstCheckIn.kind)
        assertEquals(at(11, 40), afterFirstCheckIn.triggerAt)

        // 第一组全部终态后，才轮到第二组签到
        val firstDone = SeatAttendanceRecord.of(
            SeatAttendancePlanner.groups(listOf(morning)).single(),
            checkInStatus = CheckInStatus.CHECKED_IN,
            checkOutStatus = CheckOutStatus.CHECKED_OUT,
        )
        val next = SeatAttendancePlanner.nextAction(
            listOf(morning, afternoon),
            attendance = listOf(firstDone),
            now = at(12, 30),
        )!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, next.kind)
        assertEquals(at(13, 40), next.triggerAt)
        assertEquals("R-2", next.reserveId)
    }

    @Test
    fun `已签到已签退与失败终态不重复排`() {
        val segments = listOf(segment(startMinute = 8 * 60, endMinute = 12 * 60))
        val group = SeatAttendancePlanner.groups(segments).single()
        val record: (CheckInStatus, CheckOutStatus) -> SeatAttendanceRecord = { checkIn, checkOut ->
            SeatAttendanceRecord.of(group, checkIn, checkOut)
        }

        val checkedIn = SeatAttendancePlanner.nextAction(
            segments,
            attendance = listOf(record(CheckInStatus.CHECKED_IN, CheckOutStatus.NOT_DUE)),
            now = at(7, 30),
        )!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, checkedIn.kind)
        assertEquals(at(11, 40), checkedIn.triggerAt)

        for (terminalIn in listOf(
            CheckInStatus.CHECKED_IN,
            CheckInStatus.CHECKED_IN_UNVERIFIED,
            CheckInStatus.CHECK_IN_FAILED,
            CheckInStatus.MISSED,
        )) {
            for (terminalOut in listOf(
                CheckOutStatus.CHECKED_OUT,
                CheckOutStatus.CHECKED_OUT_UNVERIFIED,
                CheckOutStatus.CHECK_OUT_FAILED,
                CheckOutStatus.MISSED,
            )) {
                assertNull(
                    SeatAttendancePlanner.nextAction(
                        segments,
                        attendance = listOf(record(terminalIn, terminalOut)),
                        now = at(7, 30),
                    ),
                    "$terminalIn / $terminalOut 都是终态，不应再排",
                )
            }
        }

        // 仅签退失败终态：签到仍会排
        val onlyOutFailed = SeatAttendancePlanner.nextAction(
            segments,
            attendance = listOf(record(CheckInStatus.NOT_YET_WINDOW, CheckOutStatus.CHECK_OUT_FAILED)),
            now = at(7, 30),
        )!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, onlyOutFailed.kind)
    }

    @Test
    fun `无预约段或全部非已预约状态时没有下一次动作`() {
        assertNull(SeatAttendancePlanner.nextAction(emptyList(), now = at(7, 30)))
        val notReserved = listOf(
            segment(status = SegmentStatus.FAILED),
            segment(status = SegmentStatus.PLANNED),
            segment(status = SegmentStatus.RESERVED_UNVERIFIED),
            segment(status = SegmentStatus.UNCOVERED),
        )
        assertNull(SeatAttendancePlanner.nextAction(notReserved, now = at(7, 30)))
        assertTrue(SeatAttendancePlanner.groups(notReserved).isEmpty())
    }

    @Test
    fun `跨日窗口_零点签到窗口与24点签退窗口`() {
        val fullDay = segment(startMinute = 0, endMinute = 24 * 60, reserveId = "R-DAY")
        val dayBefore = date.minusDays(1)
        val dayAfter = date.plusDays(1)

        val beforeOpen = SeatAttendancePlanner.nextAction(
            listOf(fullDay),
            now = LocalDateTime.of(dayBefore, java.time.LocalTime.of(23, 30)),
        )!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, beforeOpen.kind)
        assertEquals(LocalDateTime.of(dayBefore, java.time.LocalTime.of(23, 40)), beforeOpen.windowStart)
        assertEquals(LocalDateTime.of(date, java.time.LocalTime.of(0, 20)), beforeOpen.windowEnd)
        assertEquals(LocalDateTime.of(dayBefore, java.time.LocalTime.of(23, 40)), beforeOpen.triggerAt)

        val openBeforeMidnight = SeatAttendancePlanner.nextAction(
            listOf(fullDay),
            now = LocalDateTime.of(dayBefore, java.time.LocalTime.of(23, 50)),
        )!!
        assertTrue(openBeforeMidnight.windowOpen)
        assertEquals(LocalDateTime.of(dayBefore, java.time.LocalTime.of(23, 50)), openBeforeMidnight.triggerAt)

        val openAfterMidnight = SeatAttendancePlanner.nextAction(
            listOf(fullDay),
            now = LocalDateTime.of(date, java.time.LocalTime.of(0, 20)),
        )!!
        assertTrue(openAfterMidnight.windowOpen)

        val checkOut = SeatAttendancePlanner.nextAction(
            listOf(fullDay),
            now = LocalDateTime.of(date, java.time.LocalTime.of(0, 20, 1)),
        )!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, checkOut.kind)
        assertEquals(LocalDateTime.of(date, java.time.LocalTime.of(23, 40)), checkOut.windowStart)
        assertEquals(LocalDateTime.of(dayAfter, java.time.LocalTime.of(0, 20)), checkOut.windowEnd)
        assertEquals(LocalDateTime.of(date, java.time.LocalTime.of(23, 40)), checkOut.triggerAt)

        // 签退窗口跨到次日零点后仍处于开放状态
        val group = SeatAttendancePlanner.groups(listOf(fullDay)).single()
        val lateCheckOut = SeatAttendancePlanner.nextAction(
            listOf(fullDay),
            attendance = listOf(
                SeatAttendanceRecord.of(
                    group,
                    checkInStatus = CheckInStatus.CHECKED_IN,
                    checkOutStatus = CheckOutStatus.NOT_DUE,
                ),
            ),
            now = LocalDateTime.of(dayAfter, java.time.LocalTime.of(0, 10)),
        )!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, lateCheckOut.kind)
        assertTrue(lateCheckOut.windowOpen)
        assertEquals(LocalDateTime.of(dayAfter, java.time.LocalTime.of(0, 10)), lateCheckOut.triggerAt)

        assertNull(
            SeatAttendancePlanner.nextAction(
                listOf(fullDay),
                attendance = listOf(
                    SeatAttendanceRecord.of(
                        group,
                        checkInStatus = CheckInStatus.CHECKED_IN,
                        checkOutStatus = CheckOutStatus.CHECKED_OUT,
                    ),
                ),
                now = LocalDateTime.of(dayAfter, java.time.LocalTime.of(0, 10)),
            ),
        )
    }

    @Test
    fun `窗口内重试时间未到点时排到重试时刻_待核验有重试时间才继续排`() {
        val segments = listOf(segment(startMinute = 8 * 60, endMinute = 12 * 60))
        val group = SeatAttendancePlanner.groups(segments).single()
        val retryAt = at(8, 5)
        val attendance = listOf(
            SeatAttendanceRecord(
                date = date,
                seat = "001",
                groupStartMinute = 8 * 60,
                groupEndMinute = 12 * 60,
                checkInStatus = CheckInStatus.WINDOW_OPEN,
                checkOutStatus = CheckOutStatus.NOT_DUE,
                checkInRetryAt = retryAt,
            ),
        )
        val waiting = SeatAttendancePlanner.nextAction(segments, attendance, now = at(8, 0))!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, waiting.kind)
        assertEquals(retryAt, waiting.triggerAt)
        assertFalse(waiting.windowOpen)

        val due = SeatAttendancePlanner.nextAction(segments, attendance, now = retryAt)!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, due.kind)
        assertTrue(due.windowOpen)
        assertEquals(retryAt, due.triggerAt)

        val unverifiedWithRetry = attendance.map {
            it.copy(
                checkInStatus = CheckInStatus.CHECKED_IN_UNVERIFIED,
                checkOutStatus = CheckOutStatus.CHECKED_OUT,
            )
        }
        val verifyAction = SeatAttendancePlanner.nextAction(segments, unverifiedWithRetry, now = retryAt)!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, verifyAction.kind)
        assertTrue(verifyAction.windowOpen)

        // 没有重试时间的待核验保持终态，不再排
        val unverifiedNoRetry = attendance.map {
            it.copy(checkInStatus = CheckInStatus.CHECKED_IN_UNVERIFIED, checkInRetryAt = null)
        }
        val afterWindow = SeatAttendancePlanner.nextAction(segments, unverifiedNoRetry, now = at(7, 30))!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, afterWindow.kind)
        assertEquals(at(11, 40), afterWindow.triggerAt)

        // 待核验有重试时间但窗口已过期：不再排
        val expired = SeatAttendancePlanner.nextAction(segments, unverifiedWithRetry, now = at(8, 20, 1))
        assertNull(expired)
        assertEquals(group.seat, "001")
    }
}
