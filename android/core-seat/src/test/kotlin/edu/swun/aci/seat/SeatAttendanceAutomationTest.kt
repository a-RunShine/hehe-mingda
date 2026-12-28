package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatAttendanceAutomationTest {

    private val date = LocalDate.of(2026, 12, 29)
    private val dayBefore = date.minusDays(1)
    private val dayAfter = date.plusDays(1)

    private class MemoryPreferencesPort(initial: String? = null) : SeatPreferencesPort {
        var raw: String? = initial
        override fun readRaw(): String? = raw
        override fun writeRaw(raw: String) {
            this.raw = raw
        }
        override fun clear() {
            raw = null
        }
    }

    private class MemoryLedgerPort : SeatLedgerPort {
        val map = mutableMapOf<LocalDate, String>()
        var writes = 0
        override fun readRaw(date: LocalDate): String? = map[date]
        override fun writeRaw(date: LocalDate, raw: String) {
            map[date] = raw
            writes += 1
        }
        fun load(date: LocalDate): SeatLedgerRecord? =
            (SeatLedgerCodec.decode(map[date]) as? SeatLedgerLoad.Loaded)?.record
    }

    private class FakeReadPort : SeatReadPort {
        val reservationRequests = mutableListOf<LocalDate>()
        val reservationResults = ArrayDeque<SeatReservationsResult>()
        var defaultReservations: (LocalDate) -> SeatReservationsResult =
            { day -> SeatReservationsResult.Success(day, emptyList()) }
        override suspend fun readDay(request: SeatDayRequest): SeatReadResult =
            throw AssertionError("签到签退不应查询余座")
        override suspend fun myReservations(date: LocalDate): SeatReservationsResult {
            reservationRequests += date
            return reservationResults.removeFirstOrNull() ?: defaultReservations(date)
        }
    }

    private class FakeWritePort : SeatWritePort {
        val checkInCalls = mutableListOf<ReservationSegment>()
        val checkOutCalls = mutableListOf<ReservationSegment>()
        val checkInResults = ArrayDeque<SeatWriteResult>()
        val checkOutResults = ArrayDeque<SeatWriteResult>()
        override suspend fun reserve(segment: ReservationSegment): SeatWriteResult =
            throw AssertionError("签到签退不应提交预约")
        override suspend fun cancel(reserveId: String): SeatWriteResult =
            throw AssertionError("签到签退不应取消预约")
        override suspend fun checkIn(segment: ReservationSegment): SeatWriteResult {
            checkInCalls += segment
            return checkInResults.removeFirstOrNull()
                ?: SeatWriteResult.BusinessError(null, "unexpected checkIn")
        }
        override suspend fun checkOut(segment: ReservationSegment): SeatWriteResult {
            checkOutCalls += segment
            return checkOutResults.removeFirstOrNull()
                ?: SeatWriteResult.BusinessError(null, "unexpected checkOut")
        }
    }

    private class RecordingNotifier : SeatNotifier {
        val notifications = mutableListOf<SeatNotification>()
        override suspend fun notify(notification: SeatNotification) {
            notifications += notification
        }
    }

    private class MutableClock(var now: LocalDateTime)

    private class Kit(
        val prefs: MemoryPreferencesPort,
        val ledger: MemoryLedgerPort,
        val read: FakeReadPort,
        val write: FakeWritePort,
        val notifier: RecordingNotifier,
        val clock: MutableClock,
        val automation: DefaultSeatAutomation,
    ) {
        suspend fun advance(at: LocalDateTime): AttendanceRunOutcome {
            clock.now = at
            return automation.advanceAttendance(at)
        }

        fun record(day: LocalDate = LocalDate.of(2026, 12, 29)): SeatLedgerRecord? = ledger.load(day)

        fun attendance(day: LocalDate = LocalDate.of(2026, 12, 29)): SeatAttendanceRecord? =
            ledger.load(day)?.attendance?.singleOrNull()
    }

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
        LocalDateTime.of(day, LocalTime.of(hour, minute, second))

    private fun reservation(
        status: Int?,
        seat: String = "001",
        startMinute: Int = 8 * 60,
        endMinute: Int = 12 * 60,
        day: LocalDate = date,
        id: String = "R-1",
    ): SeatReservationRecord = SeatReservationRecord(id, seat, startMinute, endMinute, day, status)

    private fun reservations(
        vararg records: SeatReservationRecord,
        day: LocalDate = date,
    ): SeatReservationsResult = SeatReservationsResult.Success(day, records.toList())

    private fun kit(
        segments: List<ReservationSegment> = listOf(segment()),
        attendance: List<SeatAttendanceRecord> = emptyList(),
        ledgerDate: LocalDate = date,
        now: LocalDateTime = ledgerDate.atStartOfDay().plusHours(7),
        ledgerRaw: String? = null,
        seedLedger: Boolean = true,
    ): Kit {
        val prefsPort = MemoryPreferencesPort(null)
        val ledgerPort = MemoryLedgerPort()
        if (ledgerRaw != null) {
            ledgerPort.map[ledgerDate] = ledgerRaw
        } else if (seedLedger) {
            val first = segments.first()
            val record = SeatLedgerRecord(
                date = ledgerDate,
                room = SeatRooms.NAN_GUAN_2F_B,
                seat = first.seat,
                studyPeriod = StudyPeriod(0, SeatRules.MINUTES_PER_DAY),
                segments = segments,
                status = SeatLedgerRunStatus.SUCCESS,
                message = "已预约全部时段",
                completed = true,
                updatedAt = ledgerDate.atStartOfDay().plusHours(18),
                attendance = attendance,
            )
            ledgerPort.map[ledgerDate] = SeatLedgerCodec.encode(record)
        }
        val read = FakeReadPort()
        val write = FakeWritePort()
        val notifier = RecordingNotifier()
        val clock = MutableClock(now)
        val automation = DefaultSeatAutomation(
            preferencesPort = prefsPort,
            readPort = read,
            writePort = write,
            ledgerPort = ledgerPort,
            notifier = notifier,
            clock = { clock.now },
            sleeper = { millis -> clock.now = clock.now.plusNanos(millis * 1_000_000L) },
        )
        return Kit(prefsPort, ledgerPort, read, write, notifier, clock, automation)
    }

    private fun checkInOk(k: Kit, status: Int? = SeatReservationRecord.STATUS_IN_USE) {
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.read.reservationResults += reservations(reservation(status))
    }

    private fun checkOutOk(k: Kit, status: Int? = SeatReservationRecord.STATUS_FINISHED) {
        k.write.checkOutResults += SeatWriteResult.Ok(null)
        k.read.reservationResults += reservations(reservation(status))
    }

    private fun recordWithAttendance(
        segment: ReservationSegment,
        checkIn: CheckInStatus,
        checkOut: CheckOutStatus,
    ): SeatAttendanceRecord = SeatAttendanceRecord(
        date = segment.date,
        seat = segment.seat,
        groupStartMinute = segment.startMinute,
        groupEndMinute = segment.endMinute,
        checkInStatus = checkIn,
        checkOutStatus = checkOut,
    )

    @Test
    fun `窗口提前与延后20分钟边界_窗口内才签到并安静通知`() = runTest {
        val k = kit()
        k.read.defaultReservations = { day -> reservations(reservation(1, day = day), day = day) }
        k.write.checkInResults += SeatWriteResult.Ok("R-1")

        val before = k.advance(at(7, 39, 59))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, before)
        assertTrue(k.write.checkInCalls.isEmpty())
        assertTrue(k.notifier.notifications.isEmpty())

        val opened = k.advance(at(7, 40))
        val checkedIn = assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, opened)
        assertEquals("R-1", checkedIn.segment.reserveId)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals("001", k.write.checkInCalls.single().seat)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        assertEquals(CheckOutStatus.NOT_DUE, att.checkOutStatus)
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, n.kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, n.priority)
        assertTrue(n.title.contains("签到"))
        assertTrue(n.body.contains("001"))
        assertTrue(n.body.contains("12 月 29 日"))
        assertTrue(n.body.contains("08:00–12:00"))
        assertFalse(n.body.lowercase().contains("cookie"))
        assertFalse(n.body.contains("学号"))

        // 已终态不重复排程 / 不重复通知
        val again = k.advance(at(8, 20))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, again)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun `连续相邻同座段只在组首签到一次_只在组尾签退一次`() = runTest {
        val first = segment(startMinute = 8 * 60, endMinute = 14 * 60, reserveId = "R-1")
        val second = segment(startMinute = 14 * 60, endMinute = 18 * 60, reserveId = "R-2")
        val k = kit(segments = listOf(first, second))
        k.read.defaultReservations = { day ->
            reservations(
                reservation(1, startMinute = 8 * 60, endMinute = 18 * 60, day = day, id = "R-1"),
                day = day,
            )
        }
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.write.checkOutResults += SeatWriteResult.Ok(null)
        k.read.reservationResults += reservations(
            reservation(1, startMinute = 8 * 60, endMinute = 18 * 60, id = "R-1"),
        )
        k.read.reservationResults += reservations(
            reservation(2, startMinute = 8 * 60, endMinute = 18 * 60, id = "R-1"),
        )

        val checkedIn = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, checkedIn)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals("R-1", k.write.checkInCalls.single().reserveId)
        assertEquals(8 * 60, k.write.checkInCalls.single().startMinute)

        val middle = k.advance(at(13, 40))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, middle)
        assertEquals(1, k.write.checkInCalls.size)
        assertTrue(k.write.checkOutCalls.isEmpty())

        val checkedOut = k.advance(at(17, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedOut::class.java, checkedOut)
        assertEquals(1, k.write.checkOutCalls.size)
        assertEquals("R-2", k.write.checkOutCalls.single().reserveId)
        assertEquals(14 * 60, k.write.checkOutCalls.single().startMinute)
        assertEquals(18 * 60, k.write.checkOutCalls.single().endMinute)

        val att = k.attendance()!!
        assertEquals(8 * 60, att.groupStartMinute)
        assertEquals(18 * 60, att.groupEndMinute)
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        assertEquals(CheckOutStatus.CHECKED_OUT, att.checkOutStatus)
        assertEquals(2, k.notifier.notifications.size)
        assertTrue(k.notifier.notifications.all { it.priority == SeatNotificationPriority.QUIET_RESULT })

        k.advance(at(18, 30))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.write.checkOutCalls.size)
        assertEquals(2, k.notifier.notifications.size)
    }

    @Test
    fun `业务拒绝已经签到或已经签退_视为成功并核验记账`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "您已经签到过了")
        k.read.reservationResults += reservations(reservation(1))

        val outcome = k.advance(at(7, 50))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.read.reservationRequests.size)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `还没到时间保持窗口开放_按60秒间隔稍后重试_到窗口结束转错过且只提醒一次`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "还未到签到时间")
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "还未到签到时间")

        val first = k.advance(at(7, 40))
        val retry = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, first)
        assertEquals(at(7, 41), retry.retryAt)
        assertEquals(1, k.write.checkInCalls.size)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.WINDOW_OPEN, att.checkInStatus)
        assertEquals(at(7, 41), att.checkInRetryAt)
        assertTrue(k.notifier.notifications.isEmpty())

        // 未到 retryAt 不重复提交，也不热循环
        val early = k.advance(at(7, 40, 30))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, early)
        assertEquals(1, k.write.checkInCalls.size)

        val second = k.advance(at(7, 41))
        val retry2 = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, second)
        assertEquals(at(7, 42), retry2.retryAt)
        assertEquals(2, k.write.checkInCalls.size)

        // 窗口结束仍未成功：标记错过并高优提醒一次
        val missed = k.advance(at(8, 20, 1))
        assertInstanceOf(AttendanceRunOutcome.Missed::class.java, missed)
        val missedAtt = k.attendance()!!
        assertEquals(CheckInStatus.MISSED, missedAtt.checkInStatus)
        assertNull(missedAtt.checkInRetryAt)
        val alert = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.ATTENDANCE_MISSED, alert.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, alert.priority)
        assertTrue(alert.body.contains("001"))
        assertTrue(alert.body.contains("08:00–12:00"))

        // 重复检查点不再通知、不再提交
        k.advance(at(8, 30))
        assertEquals(1, k.notifier.notifications.size)
        assertEquals(2, k.write.checkInCalls.size)
    }

    @Test
    fun `窗口内重试间隔不超过窗口结束_窗口终点再收到未到时间直接转错过`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "还没到签到时间")
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "还没到签到时间")

        val first = k.advance(at(8, 19))
        val retry = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, first)
        assertEquals(at(8, 20), retry.retryAt)

        val last = k.advance(at(8, 20))
        val missed = assertInstanceOf(AttendanceRunOutcome.Missed::class.java, last)
        assertEquals(2, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.MISSED, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_MISSED, k.notifier.notifications.single().kind)
    }

    @Test
    fun `回包成功但核验不到_记待核验不重复提交_窗口内继续核验直到确认`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.read.reservationResults += reservations(reservation(SeatReservationRecord.STATUS_PENDING))
        k.read.reservationResults += reservations(reservation(SeatReservationRecord.STATUS_IN_USE))

        val first = k.advance(at(7, 40))
        val retry = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, first)
        assertEquals(at(7, 41), retry.retryAt)
        assertEquals(1, k.write.checkInCalls.size)
        val unverified = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN_UNVERIFIED, unverified.checkInStatus)
        assertEquals(at(7, 41), unverified.checkInRetryAt)
        assertEquals(SeatNotificationKind.ATTENDANCE_UNVERIFIED, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)

        // 窗口内继续核验：只查预约列表，不重复提交签到
        val verified = k.advance(at(7, 41))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, verified)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(2, k.read.reservationRequests.size)
        val done = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN, done.checkInStatus)
        assertNull(done.checkInRetryAt)
        assertEquals(2, k.notifier.notifications.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.last().kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.last().priority)
    }

    @Test
    fun `回包成功核验不到且窗口结束_保持待核验且不再重复提醒`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.read.reservationResults += reservations(reservation(SeatReservationRecord.STATUS_PENDING))

        val first = k.advance(at(8, 19, 50))
        assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, first)
        assertEquals(1, k.notifier.notifications.size)

        k.advance(at(8, 20, 1))
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN_UNVERIFIED, att.checkInStatus)
        assertNull(att.checkInRetryAt)
        assertEquals(1, k.notifier.notifications.size)
        assertEquals(1, k.write.checkInCalls.size)

        k.advance(at(8, 30))
        assertEquals(1, k.notifier.notifications.size)
        assertEquals(1, k.write.checkInCalls.size)
    }

    @Test
    fun `回包成功但核验列表不可用_保留成功状态并记录核验失败`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.read.reservationResults += SeatReservationsResult.TransportFailed("网络超时")

        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, outcome)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        assertTrue(att.checkInDetail!!.contains("核验失败"))
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `回包成功核验时会话过期_保留成功状态并高优提醒重新登录`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.read.reservationResults += SeatReservationsResult.SessionExpired("超星登录已过期，请重新登录")

        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.NeedsHuman::class.java, outcome)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        val alert = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.ATTENDANCE_SESSION_EXPIRED, alert.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, alert.priority)
    }

    @Test
    fun `业务拒绝其它原因_标记失败并高优通知不再重试`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "预约不存在或编号无效")

        val outcome = k.advance(at(7, 40))
        val failed = assertInstanceOf(AttendanceRunOutcome.Failed::class.java, outcome)
        assertTrue(failed.reason.contains("预约不存在"))
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECK_IN_FAILED, att.checkInStatus)
        assertTrue(att.checkInDetail!!.contains("预约不存在"))
        val alert = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.ATTENDANCE_FAILED, alert.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, alert.priority)

        k.advance(at(7, 50))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun `缺少预约编号时直接失败并高优通知_不发写请求`() = runTest {
        val k = kit(segments = listOf(segment(reserveId = null)))
        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.Failed::class.java, outcome)
        assertTrue(k.write.checkInCalls.isEmpty())
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `传输失败先核验服务端状态_已签到则记成功不重提`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.TransportFailed("连接超时")
        k.read.reservationResults += reservations(reservation(1))

        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.read.reservationRequests.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
    }

    @Test
    fun `传输失败核验确认未签到_窗口内稍后重试_不盲目重复提交`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.TransportFailed("连接超时")
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.read.reservationResults += reservations(reservation(1))

        val first = k.advance(at(7, 40))
        val retry = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, first)
        assertEquals(at(7, 41), retry.retryAt)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.read.reservationRequests.size)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.WINDOW_OPEN, att.checkInStatus)
        assertEquals(at(7, 41), att.checkInRetryAt)

        val second = k.advance(at(7, 41))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, second)
        assertEquals(2, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
    }

    @Test
    fun `传输失败且无法核验_记待核验并高优提醒_不重复提交`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.TransportFailed("连接超时")
        k.read.reservationResults += SeatReservationsResult.TransportFailed("列表查询超时")
        k.read.reservationResults += SeatReservationsResult.TransportFailed("列表查询超时")

        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN_UNVERIFIED, att.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_UNVERIFIED, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)

        k.advance(at(7, 41))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.notifier.notifications.size)
        assertEquals(CheckInStatus.CHECKED_IN_UNVERIFIED, k.attendance()!!.checkInStatus)
    }

    @Test
    fun `传输失败核验时发现预约已取消_标记失败并高优通知`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.TransportFailed("连接超时")
        k.read.reservationResults += reservations(reservation(7))

        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.Failed::class.java, outcome)
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_FAILED, k.notifier.notifications.single().kind)
        assertEquals(1, k.write.checkInCalls.size)
    }

    @Test
    fun `会话过期停止自动动作_记录失败状态并高优提醒不无限重试`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.SessionExpired("超星登录已过期，请重新登录")

        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.NeedsHuman::class.java, outcome)
        val att = k.attendance()!!
        assertEquals(CheckInStatus.CHECK_IN_FAILED, att.checkInStatus)
        assertTrue(att.checkInDetail!!.contains("登录已过期"))
        val alert = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.ATTENDANCE_SESSION_EXPIRED, alert.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, alert.priority)
        assertTrue(alert.body.contains("001"))

        k.advance(at(7, 50))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun `风控或验证码响应停止自动动作_高优通知并记失败`() = runTest {
        val k = kit()
        k.write.checkInResults += SeatWriteResult.NeedsHuman(null, "需要完成安全验证（安全验证），已停止自动预约")

        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.NeedsHuman::class.java, outcome)
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
        val alert = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.ATTENDANCE_RISK_BLOCKED, alert.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, alert.priority)

        k.advance(at(7, 50))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun `账本损坏时停止并高优通知_不发起任何写请求`() = runTest {
        val k = kit(ledgerRaw = "{broken ledger", seedLedger = false)
        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.NeedsHuman::class.java, outcome)
        assertTrue(k.write.checkInCalls.isEmpty())
        assertTrue(k.write.checkOutCalls.isEmpty())
        assertEquals(SeatNotificationKind.LEDGER_CORRUPT, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)
        assertEquals("{broken ledger", k.ledger.map[date])
    }

    @Test
    fun `部分成功段与失败段_失败段不参与连续组合并`() = runTest {
        val reserved1 = segment(startMinute = 8 * 60, endMinute = 12 * 60, reserveId = "R-1")
        val reserved2 = segment(startMinute = 12 * 60, endMinute = 14 * 60, reserveId = "R-2")
        val failed = segment(
            startMinute = 14 * 60,
            endMinute = 18 * 60,
            reserveId = null,
            status = SegmentStatus.FAILED,
        )
        val k = kit(segments = listOf(reserved1, reserved2, failed))
        k.read.defaultReservations = { day ->
            reservations(
                reservation(1, startMinute = 8 * 60, endMinute = 14 * 60, day = day, id = "R-1"),
                day = day,
            )
        }
        k.write.checkInResults += SeatWriteResult.Ok("R-1")
        k.write.checkOutResults += SeatWriteResult.Ok(null)
        k.read.reservationResults += reservations(
            reservation(1, startMinute = 8 * 60, endMinute = 14 * 60, id = "R-1"),
        )
        k.read.reservationResults += reservations(
            reservation(2, startMinute = 8 * 60, endMinute = 14 * 60, id = "R-1"),
        )

        val checkedIn = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, checkedIn)
        assertEquals("R-1", k.write.checkInCalls.single().reserveId)

        val checkedOut = k.advance(at(13, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedOut::class.java, checkedOut)
        assertEquals("R-2", k.write.checkOutCalls.single().reserveId)
        assertEquals(14 * 60, k.write.checkOutCalls.single().endMinute)

        val att = k.attendance()!!
        assertEquals(8 * 60, att.groupStartMinute)
        assertEquals(14 * 60, att.groupEndMinute)
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        assertEquals(CheckOutStatus.CHECKED_OUT, att.checkOutStatus)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.write.checkOutCalls.size)
    }

    @Test
    fun `跨日签退_读取昨天账本并在零点后窗口内完成签退`() = runTest {
        val daySegment = segment(startMinute = 16 * 60, endMinute = 24 * 60, reserveId = "R-DAY", day = dayBefore)
        val attendance = recordWithAttendance(
            daySegment,
            CheckInStatus.CHECKED_IN,
            CheckOutStatus.NOT_DUE,
        )
        val k = kit(
            segments = listOf(daySegment),
            attendance = listOf(attendance),
            ledgerDate = dayBefore,
            now = at(23, 45, 0, dayBefore),
        )
        k.write.checkOutResults += SeatWriteResult.Ok(null)
        k.read.reservationResults += SeatReservationsResult.Success(
            dayBefore,
            listOf(
                SeatReservationRecord(
                    "R-DAY",
                    "001",
                    16 * 60,
                    24 * 60,
                    dayBefore,
                    SeatReservationRecord.STATUS_FINISHED,
                ),
            ),
        )

        val before = k.advance(at(23, 30, 0, dayBefore))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, before)
        assertTrue(k.write.checkOutCalls.isEmpty())

        val outcome = k.advance(at(0, 10, 0, date))
        assertInstanceOf(AttendanceRunOutcome.CheckedOut::class.java, outcome)
        assertEquals(1, k.write.checkOutCalls.size)
        assertEquals("R-DAY", k.write.checkOutCalls.single().reserveId)
        assertEquals(dayBefore, k.read.reservationRequests.single())
        val att = k.record(dayBefore)!!.attendance.single()
        assertEquals(CheckOutStatus.CHECKED_OUT, att.checkOutStatus)
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
    }

    @Test
    fun `跨日签到_前一天深夜为次日零点开始的预约签到`() = runTest {
        val nextDaySegment = segment(startMinute = 0, endMinute = 8 * 60, reserveId = "R-NEXT", day = dayAfter)
        val k = kit(
            segments = listOf(nextDaySegment),
            ledgerDate = dayAfter,
            now = at(23, 30, 0, date),
        )
        k.write.checkInResults += SeatWriteResult.Ok("R-NEXT")
        k.read.defaultReservations = { day ->
            reservations(
                reservation(1, startMinute = 0, endMinute = 8 * 60, day = day, id = "R-NEXT"),
                day = day,
            )
        }

        val before = k.advance(at(23, 30, 0, date))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, before)
        assertTrue(k.write.checkInCalls.isEmpty())

        val outcome = k.advance(at(23, 50, 0, date))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(dayAfter, k.read.reservationRequests.single())
        assertEquals(CheckInStatus.CHECKED_IN, k.record(dayAfter)!!.attendance.single().checkInStatus)
    }

    @Test
    fun `签退窗口边界_窗口开放可签退_窗口过期转错过且只提醒一次`() = runTest {
        val segment = segment()
        val attendance = recordWithAttendance(segment, CheckInStatus.CHECKED_IN, CheckOutStatus.NOT_DUE)
        val k = kit(attendance = listOf(attendance))
        k.write.checkOutResults += SeatWriteResult.Ok(null)
        k.read.reservationResults += reservations(reservation(2))

        val before = k.advance(at(11, 39, 59))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, before)
        assertTrue(k.write.checkOutCalls.isEmpty())

        val opened = k.advance(at(11, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedOut::class.java, opened)
        assertEquals(CheckOutStatus.CHECKED_OUT, k.attendance()!!.checkOutStatus)

        val k2 = kit(attendance = listOf(attendance))
        val missed = k2.advance(at(12, 20, 1))
        assertInstanceOf(AttendanceRunOutcome.Missed::class.java, missed)
        assertEquals(CheckOutStatus.MISSED, k2.attendance()!!.checkOutStatus)
        val alert = k2.notifier.notifications.single()
        assertEquals(SeatNotificationKind.ATTENDANCE_MISSED, alert.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, alert.priority)
        assertTrue(alert.body.contains("签退"))
        k2.advance(at(12, 30))
        assertEquals(1, k2.notifier.notifications.size)
        assertTrue(k2.write.checkOutCalls.isEmpty())
    }

    @Test
    fun `签退成功核验不到_记待核验并在窗口内继续核验不重复签退`() = runTest {
        val segment = segment()
        val attendance = recordWithAttendance(segment, CheckInStatus.CHECKED_IN, CheckOutStatus.NOT_DUE)
        val k = kit(attendance = listOf(attendance))
        k.write.checkOutResults += SeatWriteResult.Ok(null)
        k.read.reservationResults += reservations(reservation(0))
        k.read.reservationResults += reservations(reservation(2))

        val first = k.advance(at(11, 40))
        val retry = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, first)
        assertEquals(at(11, 41), retry.retryAt)
        assertEquals(1, k.write.checkOutCalls.size)
        val att = k.attendance()!!
        assertEquals(CheckOutStatus.CHECKED_OUT_UNVERIFIED, att.checkOutStatus)
        assertEquals(CheckInStatus.CHECKED_IN, att.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_UNVERIFIED, k.notifier.notifications.single().kind)

        val second = k.advance(at(11, 41))
        assertInstanceOf(AttendanceRunOutcome.CheckedOut::class.java, second)
        assertEquals(1, k.write.checkOutCalls.size)
        assertEquals(CheckOutStatus.CHECKED_OUT, k.attendance()!!.checkOutStatus)
        assertEquals(2, k.read.reservationRequests.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.last().kind)
    }

    @Test
    fun `前台检查点发现窗口已过期未签到_补记错过并高优提醒`() = runTest {
        val k = kit()
        val segments = listOf(segment())
        // 模拟前台同步看到过期未终态：没有发起过任何写请求
        val needsAttention = SeatAttendancePlanner.needsAttention(segments, emptyList(), at(8, 21))
        assertTrue(needsAttention)
        assertFalse(SeatAttendancePlanner.needsAttention(segments, emptyList(), at(7, 30)))

        val outcome = k.advance(at(8, 21))
        assertInstanceOf(AttendanceRunOutcome.Missed::class.java, outcome)
        assertTrue(k.write.checkInCalls.isEmpty())
        assertEquals(CheckInStatus.MISSED, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_MISSED, k.notifier.notifications.single().kind)
    }

    @Test
    fun `页面只读投影展示连续组状态与下一次自动动作提示`() = runTest {
        val first = segment(startMinute = 8 * 60, endMinute = 14 * 60, reserveId = "R-1")
        val second = segment(startMinute = 14 * 60, endMinute = 18 * 60, reserveId = "R-2")
        val before = SeatAttendancePlanner.project(listOf(first, second), emptyList(), at(7, 30))
        assertEquals(1, before.size)
        val view = before.single()
        assertEquals(2, view.segmentCount)
        assertEquals("08:00–18:00", view.timeRangeText)
        assertEquals("待履约", view.statusLabel)
        assertTrue(view.nextActionText!!.contains("下次自动签到"))
        assertTrue(view.nextActionText!!.contains("07:40"))

        val attendance = listOf(
            SeatAttendanceRecord(
                date = date,
                seat = "001",
                groupStartMinute = 8 * 60,
                groupEndMinute = 18 * 60,
                checkInStatus = CheckInStatus.CHECKED_IN,
                checkOutStatus = CheckOutStatus.NOT_DUE,
            ),
        )
        val during = SeatAttendancePlanner.project(listOf(first, second), attendance, at(10, 0)).single()
        assertEquals("已签到", during.statusLabel)
        assertTrue(during.nextActionText!!.contains("下次自动签退"))
        assertTrue(during.nextActionText!!.contains("17:40"))

        val after = SeatAttendancePlanner.project(listOf(first, second), attendance, at(18, 30)).single()
        assertEquals("已错过签退", after.statusLabel)
    }
}
