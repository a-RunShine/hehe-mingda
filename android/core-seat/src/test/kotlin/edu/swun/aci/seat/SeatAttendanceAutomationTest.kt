package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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
        var checkInStarted: CompletableDeferred<Unit>? = null
        var checkInGate: CompletableDeferred<Unit>? = null
        override suspend fun reserve(segment: ReservationSegment): SeatWriteResult =
            throw AssertionError("签到签退不应提交预约")
        override suspend fun cancel(reserveId: String): SeatWriteResult =
            throw AssertionError("签到签退不应取消预约")
        override suspend fun checkIn(segment: ReservationSegment): SeatWriteResult {
            checkInCalls += segment
            checkInStarted?.complete(Unit)
            checkInGate?.await()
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

        suspend fun manual(
            at: LocalDateTime,
            target: SeatCheckInTarget = SeatCheckInTarget(
                date = LocalDate.of(2026, 12, 29),
                roomId = SeatRooms.NAN_GUAN_2F_B.id,
                seat = "001",
                groupStartMinute = 8 * 60,
                groupEndMinute = 12 * 60,
            ),
        ): SeatManualCheckInOutcome {
            clock.now = at
            return automation.checkInNow(at, target)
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
        roomId: Int? = null,
    ): SeatReservationRecord = SeatReservationRecord(id, seat, startMinute, endMinute, day, status, roomId = roomId)

    private fun reservations(
        vararg records: SeatReservationRecord,
        day: LocalDate = date,
    ): SeatReservationsResult.Success = SeatReservationsResult.Success(day, records.toList())

    private fun kit(
        segments: List<ReservationSegment> = listOf(segment()),
        attendance: List<SeatAttendanceRecord> = emptyList(),
        ledgerDate: LocalDate = date,
        now: LocalDateTime = ledgerDate.atStartOfDay().plusHours(7),
        ledgerRaw: String? = null,
        seedLedger: Boolean = true,
        extraLedger: Map<LocalDate, SeatLedgerRecord> = emptyMap(),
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
        extraLedger.forEach { (day, record) -> ledgerPort.map[day] = SeatLedgerCodec.encode(record) }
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

    private fun noRemoteWrite(k: Kit) {
        assertTrue(k.write.checkInCalls.isEmpty())
        assertTrue(k.write.checkOutCalls.isEmpty())
    }

    // ------------------------------------------------------------------
    // 窗口边界与自动提交
    // ------------------------------------------------------------------

    @Test
    fun beforeWindowDoesNotReadOrSubmit() = runTest {
        val k = kit()
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 39, 59)))
        assertEquals(0, k.read.reservationRequests.size)
        assertNull(k.attendance())
        noRemoteWrite(k)
        for (status in listOf(SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.FAILED, SegmentStatus.SUBMITTING)) {
            val other = kit(segments = listOf(segment(status = status)))
            other.advance(at(8, 0))
            assertEquals(0, other.read.reservationRequests.size)
            noRemoteWrite(other)
        }
    }

    @Test
    fun windowOpenBoundaryChecksInOnceAndPersists() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.read.reservationResults += reservations(reservation(1))
        k.write.checkInResults += SeatWriteResult.Ok()
        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals("R-1", k.write.checkInCalls.single().reserveId)
        val state = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN, state.checkInStatus)
        assertTrue(state.checkInAlerted)
        assertNull(state.checkInRetryAt)
        assertEquals(1, k.notifier.notifications.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)

        // 杀进程重开：新的编排实例读同一份账本，不再重复提交或提醒。
        val restarted = DefaultSeatAutomation(
            preferencesPort = k.prefs, readPort = k.read, writePort = k.write,
            ledgerPort = k.ledger, notifier = k.notifier, clock = { k.clock.now },
        )
        k.clock.now = at(7, 41)
        val again = restarted.advanceAttendance(at(7, 41))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, again)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(2, k.read.reservationRequests.size)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun windowEndBoundaryStillAllowedButOneSecondLaterMisses() = runTest {
        val onBoundary = kit()
        onBoundary.read.reservationResults += reservations(reservation(0))
        onBoundary.read.reservationResults += reservations(reservation(1))
        onBoundary.write.checkInResults += SeatWriteResult.Ok()
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, onBoundary.advance(at(8, 20)))
        assertEquals(1, onBoundary.write.checkInCalls.size)

        val late = kit()
        val missed = assertInstanceOf(AttendanceRunOutcome.Missed::class.java, late.advance(at(8, 20, 1)))
        assertEquals(CheckInStatus.MISSED, late.attendance()!!.checkInStatus)
        assertEquals(1, late.notifier.notifications.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_MISSED, late.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, late.notifier.notifications.single().priority)
        assertTrue(late.notifier.notifications.single().body.contains("001"))
        assertEquals(0, late.read.reservationRequests.size)
        noRemoteWrite(late)
        // 再次运行不重复提醒、不读取、不写入。
        late.advance(at(8, 30))
        assertEquals(1, late.notifier.notifications.size)
        assertEquals(0, late.read.reservationRequests.size)
    }

    @Test
    fun retriesNotYetTimeEverySixtySecondsThenSucceeds() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "还没到签到时间")
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        val first = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, k.advance(at(7, 40)))
        assertEquals(at(7, 41), first.retryAt)
        assertEquals(CheckInStatus.WINDOW_OPEN, k.attendance()!!.checkInStatus)
        assertEquals(at(7, 41), k.attendance()!!.checkInRetryAt)
        assertFalse(k.attendance()!!.checkInAlerted)
        assertTrue(k.notifier.notifications.isEmpty())
        assertEquals(1, k.write.checkInCalls.size)

        // 重试时间前不重复提交、不重复查询。
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 40, 30)))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.read.reservationRequests.size)

        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 41)))
        assertEquals(2, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun retriesWhenOfficialListTransportFails() = runTest {
        val k = kit()
        k.read.reservationResults += SeatReservationsResult.TransportFailed("offline")
        val first = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, k.advance(at(7, 40)))
        assertEquals(at(7, 41), first.retryAt)
        noRemoteWrite(k)
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 41)))
    }

    @Test
    fun transportFailureVerifiesFirstAndRecordsSuccessWhenAlreadyCheckedIn() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.TransportFailed("timeout")
        k.read.reservationResults += reservations(reservation(1))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 40)))
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
    }

    @Test
    fun transportFailureConfirmedPendingSchedulesRetryWithoutImmediateResubmit() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.TransportFailed("timeout")
        k.read.reservationResults += reservations(reservation(0))
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        val first = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, k.advance(at(7, 40)))
        assertEquals(at(7, 41), first.retryAt)
        assertEquals(CheckInStatus.WINDOW_OPEN, k.attendance()!!.checkInStatus)
        assertEquals(1, k.write.checkInCalls.size)
        assertTrue(k.notifier.notifications.isEmpty())
        // 重试间隔前不补提。
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 40, 30)))
        assertEquals(1, k.write.checkInCalls.size)
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 41)))
        assertEquals(2, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
    }

    @Test
    fun transportFailureWithUnconfirmedVerificationBecomesUnverifiedAndNeverResubmits() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.TransportFailed("timeout")
        k.read.reservationResults += SeatReservationsResult.TransportFailed("offline")
        val first = assertInstanceOf(AttendanceRunOutcome.Unverified::class.java, k.advance(at(7, 40)))
        assertEquals(CheckInStatus.CHECKED_IN_UNVERIFIED, k.attendance()!!.checkInStatus)
        assertEquals(at(7, 41), k.attendance()!!.checkInRetryAt)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_UNVERIFIED, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)

        // 窗口内只继续核验，不重复提交。
        k.read.reservationResults += reservations(reservation(1))
        k.advance(at(7, 41))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(2, k.notifier.notifications.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.last().kind)
    }

    @Test
    fun okResponseWithUnchangedOfficialListStaysUnverifiedThenVerifiesQuietly() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(0))
        k.read.reservationResults += reservations(reservation(1))
        val first = assertInstanceOf(AttendanceRunOutcome.Unverified::class.java, k.advance(at(7, 40)))
        assertEquals(CheckInStatus.CHECKED_IN_UNVERIFIED, k.attendance()!!.checkInStatus)
        assertEquals(at(7, 41), k.attendance()!!.checkInRetryAt)
        assertTrue(k.attendance()!!.checkInDetail!!.contains("等待校方"))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_UNVERIFIED, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)

        // 重试时间前不查询也不提交。
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 40, 30)))
        assertEquals(2, k.read.reservationRequests.size)
        assertEquals(1, k.write.checkInCalls.size)

        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 41)))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertNull(k.attendance()!!.checkInRetryAt)
        assertEquals(listOf(SeatNotificationKind.ATTENDANCE_UNVERIFIED, SeatNotificationKind.ATTENDANCE_SUCCESS),
            k.notifier.notifications.map { it.kind })
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.last().priority)
    }

    // ------------------------------------------------------------------
    // 结果分类：业务拒绝 / 会话 / 风控 / 取消
    // ------------------------------------------------------------------

    @Test
    fun officialAlreadyCheckedInSkipsWrite() = runTest {
        for (status in listOf(1, 3, 5)) {
            val k = kit()
            k.read.reservationResults += reservations(reservation(status))
            assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 40)))
            noRemoteWrite(k)
            assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
            assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
        }
    }

    @Test
    fun businessRejectAlreadyCheckedInIsVerifiedAsSuccess() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "您已签到，请勿重复操作")
        k.read.reservationResults += reservations(reservation(1))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 40)))
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
    }

    @Test
    fun businessRejectNotFoundOrExpiredFailsWithoutRetry() = runTest {
        for (message in listOf("预约记录不存在", "预约已过期", "签到时间已结束")) {
            val k = kit()
            k.read.reservationResults += reservations(reservation(0))
            k.write.checkInResults += SeatWriteResult.BusinessError(null, message)
            val outcome = k.advance(at(7, 40))
            assertInstanceOf(AttendanceRunOutcome.Failed::class.java, outcome)
            assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
            assertEquals(1, k.write.checkInCalls.size)
            assertEquals(SeatNotificationKind.ATTENDANCE_FAILED, k.notifier.notifications.single().kind)
            assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)
            k.advance(at(7, 41))
            assertEquals(1, k.write.checkInCalls.size)
            assertEquals(1, k.notifier.notifications.size)
            assertEquals(1, k.read.reservationRequests.size)
        }
    }

    @Test
    fun businessRejectCancelledMarksSegmentCancelledAndFails() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "预约已取消")
        assertInstanceOf(AttendanceRunOutcome.Failed::class.java, k.advance(at(7, 40)))
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
        assertEquals(SegmentStatus.CANCELLED, k.record()!!.segments.single().status)
        assertTrue(k.attendance()!!.checkInDetail!!.contains("取消"))
        assertEquals(1, k.notifier.notifications.size)
        // 进一步推进不再读取或写入。
        k.advance(at(7, 41))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.read.reservationRequests.size)
    }

    @Test
    fun cancelledOfficialRecordNeverSubmitsAndFails() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(7))
        assertInstanceOf(AttendanceRunOutcome.Failed::class.java, k.advance(at(7, 40)))
        noRemoteWrite(k)
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
        assertEquals(SegmentStatus.CANCELLED, k.record()!!.segments.single().status)
        assertEquals(SeatNotificationKind.ATTENDANCE_FAILED, k.notifier.notifications.single().kind)
        k.advance(at(7, 41))
        assertEquals(1, k.read.reservationRequests.size)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun finishedOfficialRecordNeverSubmits() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(2))
        assertInstanceOf(AttendanceRunOutcome.Failed::class.java, k.advance(at(7, 40)))
        noRemoteWrite(k)
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
    }

    @Test
    fun ambiguousOfficialListStopsWithHighAlertAndNoWrite() = runTest {
        val ok = reservation(1)
        for (list in listOf(
            reservations(ok).copy(completePage = false),
            reservations(ok, ok.copy(status = 0)),
            SeatReservationsResult.BusinessError(null, "官方页面需要确认"),
        )) {
            val k = kit()
            k.read.reservationResults += list
            k.read.reservationResults += list
            k.advance(at(7, 40))
            noRemoteWrite(k)
            assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, k.attendance()!!.checkInStatus)
            assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)
        }
    }

    @Test
    fun sessionExpiredStopsWithHighAlertAndMissesAtWindowEnd() = runTest {
        val k = kit()
        k.read.reservationResults += SeatReservationsResult.SessionExpired("重新登录")
        val blocked = k.advance(at(7, 40))
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, k.attendance()!!.checkInStatus)
        assertTrue(k.attendance()!!.checkInDetail!!.contains("重新登录"))
        assertNull(k.attendance()!!.checkInRetryAt)
        noRemoteWrite(k)
        assertEquals(1, k.notifier.notifications.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_SESSION_EXPIRED, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)

        // 定时推进不会盲目重复请求；提醒也只发一次。
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 41)))
        noRemoteWrite(k)
        assertEquals(1, k.read.reservationRequests.size)
        assertEquals(1, k.notifier.notifications.size)

        // 运行到窗口结束检查点：记错过并高优提醒，之后不再读取。
        val missed = k.advance(at(8, 21))
        assertInstanceOf(AttendanceRunOutcome.Missed::class.java, missed)
        assertEquals(CheckInStatus.MISSED, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_MISSED, k.notifier.notifications.last().kind)
        assertEquals(2, k.notifier.notifications.size)
        val readsAtEnd = k.read.reservationRequests.size
        k.advance(at(8, 30))
        assertEquals(readsAtEnd, k.read.reservationRequests.size)
        assertEquals(2, k.notifier.notifications.size)
    }

    @Test
    fun sessionExpiredRecoversAutomaticallyOnForegroundAfterRelogin() = runTest {
        val k = kit()
        k.read.reservationResults += SeatReservationsResult.SessionExpired("重新登录")
        k.advance(at(7, 40))
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, k.attendance()!!.checkInStatus)
        // 重新登录后回到前台：显式 resumeBlocked 才会继续自动尝试。
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 41)))
        noRemoteWrite(k)
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java,
            k.automation.advanceAttendance(at(7, 42), resumeBlocked = true))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
    }

    @Test
    fun riskBlockedStopsWriteWithHighAlertAndRetriesAfterSessionRecovers() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.NeedsHuman(null, "需要完成验证码")
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        k.advance(at(7, 40))
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, k.attendance()!!.checkInStatus)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(1, k.notifier.notifications.size)
        assertEquals(SeatNotificationKind.ATTENDANCE_RISK_BLOCKED, k.notifier.notifications.single().kind)
        // 窗口中不盲目立即重发；按 60 秒间隔再看。
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 40, 30)))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(7, 41)))
        assertEquals(1, k.write.checkInCalls.size)
        // 处理完验证后回到前台，可继续自动签到。
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java,
            k.automation.advanceAttendance(at(7, 42), resumeBlocked = true))
        assertEquals(2, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.last().kind)
    }

    // ------------------------------------------------------------------
    // 连续组、多个预约、跨日
    // ------------------------------------------------------------------

    @Test
    fun adjacentSegmentsWithSameReservationGoThroughOneCheckIn() = runTest {
        val first = segment(startMinute = 8 * 60, endMinute = 10 * 60, reserveId = "R-1")
        val second = segment(startMinute = 10 * 60, endMinute = 12 * 60, reserveId = "R-1")
        val k = kit(segments = listOf(first, second))
        k.read.reservationResults += reservations(reservation(0, startMinute = 8 * 60, endMinute = 12 * 60))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1, startMinute = 8 * 60, endMinute = 12 * 60))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 40)))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(first, k.write.checkInCalls.single())
        val state = k.attendance()!!
        assertEquals(CheckInStatus.CHECKED_IN, state.checkInStatus)
        assertEquals(8 * 60, state.groupStartMinute)
        assertEquals(12 * 60, state.groupEndMinute)
    }

    @Test
    fun independentGroupsOnSameDayAreProcessedByTheirOwnWindows() = runTest {
        val morning = segment(startMinute = 8 * 60, endMinute = 12 * 60, reserveId = "R-1")
        val afternoon = segment(startMinute = 14 * 60, endMinute = 18 * 60, reserveId = "R-2")
        val k = kit(segments = listOf(morning, afternoon))
        k.read.reservationResults += reservations(reservation(0, id = "R-1"), reservation(0, startMinute = 14 * 60, endMinute = 18 * 60, id = "R-2"))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1, id = "R-1"), reservation(0, startMinute = 14 * 60, endMinute = 18 * 60, id = "R-2"))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 50)))
        assertEquals(listOf("R-1"), k.write.checkInCalls.map { it.reserveId })

        k.read.reservationResults += reservations(reservation(1, id = "R-1"), reservation(0, startMinute = 14 * 60, endMinute = 18 * 60, id = "R-2"))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1, id = "R-1"), reservation(1, startMinute = 14 * 60, endMinute = 18 * 60, id = "R-2"))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(13, 45)))
        assertEquals(listOf("R-1", "R-2"), k.write.checkInCalls.map { it.reserveId })
        val states = k.record()!!.attendance.associateBy { it.groupStartMinute }
        assertEquals(CheckInStatus.CHECKED_IN, states.getValue(8 * 60).checkInStatus)
        assertEquals(CheckInStatus.CHECKED_IN, states.getValue(14 * 60).checkInStatus)
    }

    @Test
    fun crossDayCheckInWindowOpensBeforeMidnight() = runTest {
        val midnightSeat = segment(startMinute = 0, endMinute = 4 * 60, reserveId = "R-DAY")
        val k = kit(segments = listOf(midnightSeat), ledgerDate = date)
        k.read.reservationResults += reservations(reservation(0, startMinute = 0, endMinute = 4 * 60, id = "R-DAY"))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1, startMinute = 0, endMinute = 4 * 60, id = "R-DAY"))
        // 23:50 在次日 00:00 开始的窗口（前一日 23:40–00:20）内。
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(23, 50, day = dayBefore)))
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance(date)!!.checkInStatus)
    }

    @Test
    fun `跨日签退_仍不自动提交_只观察校方状态`() = runTest {
        val booking = segment(startMinute = 21 * 60, endMinute = 1440, day = dayBefore)
        val k = kit(segments = listOf(booking), ledgerDate = dayBefore)
        k.read.reservationResults += reservations(reservation(2, day = dayBefore, startMinute = 21 * 60, endMinute = 1440), day = dayBefore)
        k.advance(at(0, 5))
        assertEquals(CheckOutStatus.CHECKED_OUT, k.attendance(dayBefore)!!.checkOutStatus)
        noRemoteWrite(k)
    }

    @Test
    fun checkoutUnverifiedIsTerminalAndNeverWrites() = runTest {
        val group = SeatAttendancePlanner.groups(listOf(segment())).single()
        val seeded = SeatAttendanceRecord.of(
            group,
            checkInStatus = CheckInStatus.CHECKED_IN,
            checkOutStatus = CheckOutStatus.CHECKED_OUT_UNVERIFIED,
        )
        val k = kit(attendance = listOf(seeded))
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, k.advance(at(11, 45)))
        noRemoteWrite(k)
        assertEquals(0, k.read.reservationRequests.size)
        val view = SeatAttendancePlanner.project(listOf(segment()), listOf(seeded), at(11, 45)).single()
        assertEquals(CheckOutStatus.CHECKED_OUT_UNVERIFIED, view.checkOutStatus)
        assertEquals("签退结果待核验", view.statusLabel)
    }

    // ------------------------------------------------------------------
    // 候选来源、账本损坏
    // ------------------------------------------------------------------

    @Test
    fun pendingRowOnlyInOfficialListEntersScheduleAndChecksIn() = runTest {
        val mine = segment(seat = "001", reserveId = "R-A")
        val k = kit(segments = listOf(mine))
        val officialOther = reservation(0, seat = "013", id = "R-B", roomId = SeatRooms.NAN_GUAN_2F_B.id)
        val officialMine = reservation(0, seat = "001", id = "R-A", roomId = SeatRooms.NAN_GUAN_2F_B.id)
        k.read.reservationResults += reservations(officialMine, officialOther)
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1, seat = "001", id = "R-A"), officialOther)
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1, seat = "001", id = "R-A"), reservation(1, seat = "013", id = "R-B"))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(at(7, 40)))
        assertEquals(listOf("R-A", "R-B"), k.write.checkInCalls.map { it.reserveId })
        val record = k.record()!!
        // 校方列表只是只读输入：不把 013 座位写进预约账本段或账本履约列表。
        assertEquals(1, record.segments.size)
        assertEquals("001", record.segments.single().seat)
        assertEquals(1, record.attendance.size)
        assertEquals("001", record.attendance.single().seat)
        assertEquals(CheckInStatus.CHECKED_IN, record.attendance.single().checkInStatus)
    }

    @Test
    fun corruptLedgerStopsWithoutReadOrWrite() = runTest {
        val k = kit(ledgerRaw = "bad")
        val outcome = k.advance(at(7, 40))
        assertInstanceOf(AttendanceRunOutcome.NeedsHuman::class.java, outcome)
        assertEquals(SeatNotificationKind.LEDGER_CORRUPT, k.notifier.notifications.single().kind)
        assertEquals(0, k.read.reservationRequests.size)
        noRemoteWrite(k)
        val manual = k.manual(at(7, 40))
        assertInstanceOf(SeatManualCheckInOutcome.Failed::class.java, manual)
        noRemoteWrite(k)
    }

    // ------------------------------------------------------------------
    // 页面「立即签到」手动入口
    // ------------------------------------------------------------------

    @Test
    fun manualCheckInSucceedsInsideWindow() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        val target = SeatAttendancePlanner.project(k.record()!!.segments, k.record()!!.attendance, at(7, 45)).single().checkInTarget()!!
        val outcome = k.manual(at(7, 45), target)
        assertInstanceOf(SeatManualCheckInOutcome.CheckedIn::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.single().kind)
    }

    @Test
    fun manualCheckInStillWorksAfterAutomaticRetryFailure() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "还没到时间")
        assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, k.advance(at(7, 40)))
        assertEquals(1, k.write.checkInCalls.size)

        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        // 在重试时间 7:41 之前手动点也能立即补签。
        val outcome = k.manual(at(7, 40, 30))
        assertInstanceOf(SeatManualCheckInOutcome.CheckedIn::class.java, outcome)
        assertEquals(2, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
    }

    @Test
    fun manualCheckInOutsideWindowOrWhenNotNeededDoesNotWrite() = runTest {
        val before = kit()
        val early = before.manual(at(7, 30))
        assertInstanceOf(SeatManualCheckInOutcome.OutOfWindow::class.java, early)
        assertEquals(0, before.read.reservationRequests.size)
        noRemoteWrite(before)

        val after = kit()
        val late = after.manual(at(8, 21))
        assertInstanceOf(SeatManualCheckInOutcome.OutOfWindow::class.java, late)
        assertTrue(late.message.contains("窗口已过"))
        noRemoteWrite(after)
        assertEquals(0, after.read.reservationRequests.size)

        val group = SeatAttendancePlanner.groups(listOf(segment())).single()
        val done = kit(attendance = listOf(SeatAttendanceRecord.of(group, checkInStatus = CheckInStatus.CHECKED_IN)))
        val notNeeded = done.manual(at(7, 45))
        assertInstanceOf(SeatManualCheckInOutcome.NotNeeded::class.java, notNeeded)
        noRemoteWrite(done)
    }

    @Test
    fun manualCheckInReportsHonestFailureForSessionExpired() = runTest {
        val k = kit()
        k.read.reservationResults += SeatReservationsResult.SessionExpired("重新登录")
        val outcome = k.manual(at(7, 45))
        assertInstanceOf(SeatManualCheckInOutcome.SessionExpired::class.java, outcome)
        noRemoteWrite(k)
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_SESSION_EXPIRED, k.notifier.notifications.single().kind)
    }

    @Test
    fun manualCheckInReportsTypedOutcomeForRiskAndRetryableReject() = runTest {
        val risk = kit()
        risk.read.reservationResults += reservations(reservation(0))
        risk.write.checkInResults += SeatWriteResult.NeedsHuman("captcha", "验证码")
        val riskOutcome = risk.manual(at(7, 45))
        assertInstanceOf(SeatManualCheckInOutcome.RiskBlocked::class.java, riskOutcome)
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, risk.attendance()!!.checkInStatus)

        val retry = kit()
        retry.read.reservationResults += reservations(reservation(0))
        retry.write.checkInResults += SeatWriteResult.BusinessError("500", "系统繁忙")
        val retryOutcome = retry.manual(at(7, 45))
        assertInstanceOf(SeatManualCheckInOutcome.RetryableFailed::class.java, retryOutcome)
        assertEquals(CheckInStatus.WINDOW_OPEN, retry.attendance()!!.checkInStatus)
    }

    @Test
    fun manualCheckInReportsBusinessFailureHonestly() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.BusinessError(null, "预约记录不存在")
        val outcome = k.manual(at(7, 45))
        assertInstanceOf(SeatManualCheckInOutcome.Failed::class.java, outcome)
        assertTrue(outcome.message.contains("不存在"))
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
    }

    @Test
    fun manualAndAutomaticNeverDoubleSubmit() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        k.write.checkInStarted = CompletableDeferred()
        k.write.checkInGate = CompletableDeferred()
        val auto = async { k.automation.advanceAttendance(at(7, 40)) }
        k.write.checkInStarted!!.await()
        k.clock.now = at(7, 40, 10)
        val manual = k.automation.checkInNow(
            k.clock.now,
            SeatCheckInTarget(date, SeatRooms.NAN_GUAN_2F_B.id, "001", 8 * 60, 12 * 60),
        )
        assertInstanceOf(SeatManualCheckInOutcome.Busy::class.java, manual)
        assertTrue(manual.message.contains("正在签到中"))
        k.write.checkInGate!!.complete(Unit)
        val outcome = auto.await()
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
    }

    @Test
    fun defaultSeatDeskExposesSameManualCheckInFlow() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1))
        val session = object : ChaoxingSessionPort {
            override fun hasCookie() = true
            override fun clear(): ChaoxingClearOutcome = error("unexpected")
        }
        val desk = DefaultSeatDesk(
            preferencesPort = k.prefs,
            readPort = k.read,
            session = session,
            ledgerPort = k.ledger,
            clock = { k.clock.now },
            writePort = k.write,
            notifier = k.notifier,
        )
        val outcome = desk.checkInNow(
            at(7, 45),
            SeatCheckInTarget(date, SeatRooms.NAN_GUAN_2F_B.id, "001", 8 * 60, 12 * 60),
        )
        assertInstanceOf(SeatManualCheckInOutcome.CheckedIn::class.java, outcome)
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals(CheckInStatus.CHECKED_IN, desk.loadAttendanceStatus()
            .let { (it as SeatAttendanceStatus.Present).groups.single().checkInStatus })
    }

    @Test
    fun projectionExposesManualCheckInOnlyInsideWindowAndNotAfterSuccess() = runTest {
        val segments = listOf(segment())
        val before = SeatAttendancePlanner.project(segments, emptyList(), at(7, 30)).single()
        assertFalse(before.canCheckInNow)
        assertEquals(CheckInStatus.NOT_YET_WINDOW, before.checkInStatus)
        assertEquals("待履约", before.statusLabel)
        assertNull(before.checkInTarget())

        val open = SeatAttendancePlanner.project(segments, emptyList(), at(7, 50)).single()
        assertTrue(open.canCheckInNow)
        assertEquals(CheckInStatus.WINDOW_OPEN, open.checkInStatus)
        assertEquals("签到窗口开放", open.statusLabel)
        assertNotNull(open.checkInTarget())
        assertTrue(open.nextActionText!!.contains("自动签到"))

        val group = SeatAttendancePlanner.groups(segments).single()
        for (status in listOf(
            CheckInStatus.CHECKED_IN,
            CheckInStatus.CHECKED_IN_UNVERIFIED,
            CheckInStatus.CHECK_IN_FAILED,
        )) {
            val view = SeatAttendancePlanner.project(
                segments, listOf(SeatAttendanceRecord.of(group, status)), at(7, 50),
            ).single()
            assertFalse(view.canCheckInNow, status.name)
        }
        val blocked = SeatAttendancePlanner.project(
            segments,
            listOf(SeatAttendanceRecord.of(group, CheckInStatus.OFFICIAL_ACTION_REQUIRED)),
            at(7, 50),
        ).single()
        assertTrue(blocked.canCheckInNow)
        assertTrue(blocked.nextActionText!!.contains("立即签到"))

        val closed = SeatAttendancePlanner.project(segments, emptyList(), at(8, 21)).single()
        assertFalse(closed.canCheckInNow)
    }

    @Test
    fun blockedCheckInIsNotScheduledWithoutRetryButForegroundAttentionStaysOn() = runTest {
        val segments = listOf(segment())
        val group = SeatAttendancePlanner.groups(segments).single()
        val blocked = SeatAttendanceRecord.of(group, CheckInStatus.OFFICIAL_ACTION_REQUIRED)
        val next = SeatAttendancePlanner.nextAction(segments, listOf(blocked), at(7, 41))!!
        assertEquals(SeatAttendanceActionKind.CHECK_OUT, next.kind)
        assertTrue(SeatAttendancePlanner.needsAttention(segments, listOf(blocked), at(7, 41)))
        val retry = blocked.copy(checkInRetryAt = at(7, 41))
        val scheduled = SeatAttendancePlanner.nextAction(segments, listOf(retry), at(7, 40))!!
        assertEquals(SeatAttendanceActionKind.CHECK_IN, scheduled.kind)
        assertEquals(at(7, 41), scheduled.triggerAt)
        assertFalse(scheduled.windowOpen)
    }

    @Test
    fun targetDateLookupIgnoresNewerTomorrowRecord() = runTest {
        val k = kit()
        val tomorrow = k.record()!!.copy(date = dayAfter, segments = listOf(segment(day = dayAfter)), updatedAt = dayAfter.atStartOfDay())
        k.ledger.map[dayAfter] = SeatLedgerCodec.encode(tomorrow)
        val session = object : ChaoxingSessionPort {
            override fun hasCookie() = false
            override fun clear(): ChaoxingClearOutcome = error("unexpected")
        }
        val desk = DefaultSeatDesk(k.prefs, k.read, session, k.ledger, clock = { at(8, 0) })
        assertEquals(dayAfter, (desk.loadTodayResult() as SeatTodayResult.Present).record.date)
        assertEquals(date, (desk.loadResultFor(date) as SeatTodayResult.Present).record.date)
        assertEquals(SeatTodayResult.Missing, desk.loadResultFor(dayBefore))
    }

    @Test
    fun refreshBeforeCheckOutWindowDoesNotWriteCheckOutOrAlert() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        OfficialSeatAttendance(k.read, SeatLedgerStore(k.ledger), k.notifier::notify).refresh(at(7, 0), date)
        assertNull(k.attendance())
        assertTrue(k.notifier.notifications.isEmpty())

        k.read.reservationResults += reservations(reservation(1))
        OfficialSeatAttendance(k.read, SeatLedgerStore(k.ledger), k.notifier::notify).refresh(at(8, 5), date)
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(CheckOutStatus.NOT_DUE, k.attendance()!!.checkOutStatus)
        assertTrue(k.notifier.notifications.none { it.title.contains("签退") })

        k.read.reservationResults += reservations(reservation(1))
        OfficialSeatAttendance(k.read, SeatLedgerStore(k.ledger), k.notifier::notify).refresh(at(11, 35), date)
        assertEquals(CheckOutStatus.NOT_DUE, k.attendance()!!.checkOutStatus)
        assertTrue(k.notifier.notifications.none { it.title.contains("签退") })
    }

    @Test
    fun businessRejectUnknownInWindowRetriesAndKeepsManualButton() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.write.checkInResults += SeatWriteResult.BusinessError("500", "系统繁忙，请稍后再试")
        val outcome = k.advance(at(7, 50))
        assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, outcome)
        val entry = k.attendance()!!
        assertEquals(CheckInStatus.WINDOW_OPEN, entry.checkInStatus)
        assertEquals(at(7, 51), entry.checkInRetryAt)
        val view = SeatAttendancePlanner.project(k.record()!!.segments, k.record()!!.attendance, at(7, 50)).single()
        assertTrue(view.canCheckInNow)
    }

    @Test
    fun officialPendingRowWithoutRoomIdOrNonAlignedTimeIsIncluded() = runTest {
        val k = kit()
        val nonAligned = SeatReservationRecord(
            reserveId = "R-EXT-1",
            seat = "025",
            startMinute = 12 * 60 + 15,
            endMinute = 14 * 60 + 45,
            date = date,
            status = SeatReservationRecord.STATUS_PENDING,
            roomId = null,
            roomName = "北馆1F",
        )
        k.read.reservationResults += reservations(reservation(1), nonAligned)
        k.write.checkInResults += SeatWriteResult.Ok()
        k.read.reservationResults += reservations(reservation(1), nonAligned.copy(status = 1))
        k.advance(at(12, 0))
        assertEquals(1, k.write.checkInCalls.size)
        assertEquals("R-EXT-1", k.write.checkInCalls.single().reserveId)
    }

    @Test
    fun nextActionTextAfterWindowEndDoesNotPromptCheckInButton() = runTest {
        val segments = listOf(segment())
        val group = SeatAttendancePlanner.groups(segments).single()
        val blocked = SeatAttendanceRecord.of(group, CheckInStatus.OFFICIAL_ACTION_REQUIRED)
        val after = SeatAttendancePlanner.project(segments, listOf(blocked), at(8, 25)).single()
        assertFalse(after.canCheckInNow)
        assertFalse(after.nextActionText.orEmpty().contains("立即签到"))
    }

    @Test
    fun nextActionTextInWindowShowsConcreteRetryTime() = runTest {
        val segments = listOf(segment())
        val group = SeatAttendancePlanner.groups(segments).single()
        val retry = SeatAttendanceRecord.of(group, CheckInStatus.WINDOW_OPEN).copy(checkInRetryAt = at(7, 52))
        val view = SeatAttendancePlanner.project(segments, listOf(retry), at(7, 51)).single()
        assertTrue(view.nextActionText.orEmpty().contains("07:52"))
    }

    @Test
    fun checkOutWindowOpenKeepsBaselineLabel() = runTest {
        val segments = listOf(segment())
        val group = SeatAttendancePlanner.groups(segments).single()
        val checkedIn = SeatAttendanceRecord.of(group, CheckInStatus.CHECKED_IN)
        val view = SeatAttendancePlanner.project(segments, listOf(checkedIn), at(11, 45)).single()
        assertEquals("已到本机签退提醒时间", view.statusLabel)
    }

    @Test
    fun officialOnlyPendingRowEntersScheduleRetryAndUiWithoutTouchingLedger() = runTest {
        val prefs = MemoryPreferencesPort()
        val ledger = MemoryLedgerPort()
        val snapshot = InMemorySeatOfficialSnapshotPort()
        val read = FakeReadPort()
        val write = FakeWritePort()
        val notifier = RecordingNotifier()
        val clock = MutableClock(at(10, 0))
        val session = object : ChaoxingSessionPort {
            override fun hasCookie() = true
            override fun clear(): ChaoxingClearOutcome = error("unexpected")
        }
        val external = SeatReservationRecord(
            reserveId = "R-ONLY-1",
            seat = "019",
            startMinute = 12 * 60,
            endMinute = 15 * 60,
            date = date,
            status = SeatReservationRecord.STATUS_PENDING,
            roomId = SeatRooms.NAN_GUAN_2F_B.id,
            roomName = SeatRooms.NAN_GUAN_2F_B.name,
        )
        val desk = DefaultSeatDesk(prefs, read, session, ledger, { clock.now }, writePort = write, notifier = notifier, snapshotPort = snapshot)
        val automation = DefaultSeatAutomation(prefs, read, write, ledger, notifier, { clock.now }, snapshotPort = snapshot)

        // 前台刷新只读预约列表后，独有待履约记录进入快照，但绝不写入预约账本。
        read.reservationResults += reservations(external)
        desk.loadReservationBook(date)
        assertNull(ledger.readRaw(date))

        // 进入窗口后，页面投影给出可手动签到按钮。
        clock.now = at(11, 45)
        val status = desk.loadAttendanceStatus() as SeatAttendanceStatus.Present
        assertEquals("019", status.groups.single().seat)
        assertTrue(status.groups.single().canCheckInNow)

        // 首次自动签到遇到未知业务拒绝，写入快照 retryAt，跨轮仍能保留并按 60s 重试。
        read.reservationResults += reservations(external)
        write.checkInResults += SeatWriteResult.BusinessError("500", "系统繁忙")
        val first = automation.advanceAttendance(at(11, 45))
        assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, first)
        assertNull(ledger.readRaw(date))
        val retryAt = (first as AttendanceRunOutcome.RetryLater).retryAt
        assertEquals(at(11, 46), retryAt)

        // 下一轮到重试时刻成功签到并核验通过。
        read.reservationResults += reservations(external)
        write.checkInResults += SeatWriteResult.Ok()
        read.reservationResults += reservations(external.copy(status = SeatReservationRecord.STATUS_IN_USE))
        val second = automation.advanceAttendance(at(11, 46))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, second)
        assertNull(ledger.readRaw(date))
        val after = (desk.loadAttendanceStatus() as SeatAttendanceStatus.Present).groups.single()
        assertEquals(CheckInStatus.CHECKED_IN, after.checkInStatus)
        assertFalse(after.canCheckInNow)
    }

    @Test
    fun checkOutRetryAtIsCappedToWindowEnd() = runTest {
        val k = kit(attendance = listOf(
            SeatAttendanceRecord.of(
                SeatAttendancePlanner.groups(listOf(segment())).single(),
                checkInStatus = CheckInStatus.CHECKED_IN,
            ),
        ))
        k.read.reservationResults += reservations(reservation(1))
        val outcome = k.advance(at(12, 18))
        assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, outcome)
        assertEquals(at(12, 20), (outcome as AttendanceRunOutcome.RetryLater).retryAt)
        assertEquals(at(12, 20), k.attendance()!!.checkOutRetryAt)
        assertTrue(k.write.checkOutCalls.isEmpty())
    }

    @Test
    fun sameSeatAndTimeDifferentRoomsCannotShareAttendanceEvenOnOldLedgers() = runTest {
        val a = segment()
        val b = a.copy(room = SeatRoom(999, "其它区域"), reserveId = "R-2")
        val legacy = SeatAttendanceRecord(date, a.seat, a.startMinute, a.endMinute, CheckInStatus.CHECKED_IN)
        val k = kit(segments = listOf(a, b), attendance = listOf(legacy))
        k.read.reservationResults += reservations(
            reservation(0).copy(roomId = a.room.id),
            reservation(1, id = "R-2").copy(roomId = b.room.id),
        )
        k.write.checkInResults += SeatWriteResult.SessionExpired("expired")
        k.advance(at(8, 0))
        val rec = k.record()!!
        val views = SeatAttendancePlanner.project(rec.segments, rec.attendance, at(8, 0)).associateBy { it.roomId }
        assertEquals(CheckInStatus.CHECKED_IN, views[b.room.id]!!.checkInStatus)
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, views[a.room.id]!!.checkInStatus)
    }

    @Test
    fun adjacentIndependentOrdersDoNotInheritFirstCheckIn() = runTest {
        val second = segment(startMinute = 12 * 60, endMinute = 16 * 60, reserveId = "R-2")
        val k = kit(segments = listOf(segment(), second))
        k.read.reservationResults += reservations(
            reservation(1),
            reservation(0, startMinute = 12 * 60, endMinute = 16 * 60, id = "R-2"),
        )
        k.advance(at(8, 1))
        val rec = k.record()!!
        val views = SeatAttendancePlanner.project(rec.segments, rec.attendance, at(8, 1))
        assertEquals(listOf(CheckInStatus.CHECKED_IN, CheckInStatus.NOT_YET_WINDOW), views.map { it.checkInStatus })
        noRemoteWrite(k)
    }

    @Test
    fun incompleteConflictingOrAmbiguousListNeverChecksInOrMarksSuccess() = runTest {
        val ok = reservation(1)
        for ((index, r) in listOf(
            reservations(ok).copy(completePage = false),
            reservations(ok, ok.copy(status = 0)),
            reservations(ok.copy(reserveId = "different")),
            reservations(ok.copy(roomId = 123)),
            reservations(ok.copy(date = null)),
            reservations(ok.copy(status = null)),
            reservations(ok.copy(reserveId = null, roomId = null)),
            reservations(ok.copy(reserveId = null, roomId = segment().room.id, startMinute = 481)),
        ).withIndex()) {
            val k = kit()
            k.read.reservationResults += r
            k.advance(at(8, 0))
            val att = k.record()!!.attendance.singleOrNull()
            assertNotNull(att, "case #$index attendance=${k.record()!!.attendance}")
            assertTrue(att!!.checkInStatus != CheckInStatus.CHECKED_IN, "case #$index status=${att.checkInStatus}")
            noRemoteWrite(k)
        }
    }

    @Test
    fun explicitOfficialRefreshCanDiscoverEarlySchoolChangeButNeverChecksIn() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(7))
        OfficialSeatAttendance(k.read, SeatLedgerStore(k.ledger), k.notifier::notify).refresh(at(7, 0), date)
        assertEquals(SegmentStatus.CANCELLED, k.record()!!.segments.single().status)
        assertEquals(SeatNotificationKind.ATTENDANCE_FAILED, k.notifier.notifications.single().kind)
        noRemoteWrite(k)
    }
}
