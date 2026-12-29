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
    ): SeatReservationsResult.Success = SeatReservationsResult.Success(day, records.toList())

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

    private fun noRemoteWrite(k: Kit) {
        assertTrue(k.write.checkInCalls.isEmpty())
        assertTrue(k.write.checkOutCalls.isEmpty())
    }

    @Test
    fun beforeReminderOrWithoutConfirmedBookingDoesNotEvenRead() = runTest {
        val future = kit()
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, future.advance(at(7, 39, 59)))
        assertEquals(0, future.read.reservationRequests.size)
        assertNull(future.attendance())
        noRemoteWrite(future)
        for (status in listOf(SegmentStatus.RESERVED_UNVERIFIED, SegmentStatus.FAILED, SegmentStatus.SUBMITTING)) {
            val k = kit(segments = listOf(segment(status = status)))
            k.advance(at(8, 0))
            assertEquals(0, k.read.reservationRequests.size)
            noRemoteWrite(k)
        }
    }

    @Test
    fun dueBookingShowsOfficialPendingThenConfirmsOnlyAfterOfficialChange() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.read.reservationResults += reservations(reservation(1))
        val pending = assertInstanceOf(AttendanceRunOutcome.RetryLater::class.java, k.advance(at(7, 40)))
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, k.attendance()!!.checkInStatus)
        assertTrue(pending.reason.contains("待履约"))
        assertFalse(k.notifier.notifications.single().body.contains("已提交"))
        k.advance(at(7, 41))
        assertEquals(1, k.read.reservationRequests.size)
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, k.advance(pending.retryAt))
        assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
        assertEquals(SeatNotificationKind.ATTENDANCE_SUCCESS, k.notifier.notifications.last().kind)
        k.advance(pending.retryAt.plusSeconds(1))
        assertEquals(2, k.read.reservationRequests.size)
        noRemoteWrite(k)
    }

    @Test
    fun securityOrLoginChallengeStopsPollingAndManualRefreshOnlyReads() = runTest {
        for (r in listOf(SeatReservationsResult.SessionExpired("重新登录"),
                SeatReservationsResult.BusinessError(null,"安全验证"))) {
            val k = kit()
            k.read.reservationResults += r
            assertInstanceOf(AttendanceRunOutcome.NeedsHuman::class.java, k.advance(at(7, 40)))
            assertEquals(CheckInStatus.STATUS_UNKNOWN, k.attendance()!!.checkInStatus)
            assertNull(k.attendance()!!.checkInRetryAt)
            k.advance(at(8, 0))
            assertEquals(1, k.read.reservationRequests.size)
            k.read.reservationResults += reservations(reservation(1))
            OfficialSeatAttendance(k.read, SeatLedgerStore(k.ledger)) { }.refresh(at(8, 35), date)
            assertEquals(CheckInStatus.CHECKED_IN, k.attendance()!!.checkInStatus)
            noRemoteWrite(k)
        }
    }

    @Test
    fun incompleteConflictingOrAmbiguousListNeverMeansSuccess() = runTest {
        val ok = reservation(1)
        for (r in listOf(
            reservations(ok).copy(completePage = false),
            reservations(ok, ok.copy(status = 0)),
            reservations(ok.copy(reserveId = "different")),
            reservations(ok.copy(roomId = 123)),
            reservations(ok.copy(date = null)),
            reservations(ok.copy(status = null)),
            reservations(ok.copy(reserveId = null, roomId = null)),
            reservations(ok.copy(reserveId = null, roomId = segment().room.id, startMinute = 481)),
            SeatReservationsResult.TransportFailed("offline"),
        )) {
            val k = kit()
            k.read.reservationResults += r
            k.advance(at(8, 0))
            assertEquals(CheckInStatus.STATUS_UNKNOWN, k.attendance()!!.checkInStatus)
            noRemoteWrite(k)
        }
        val exact = kit(segments = listOf(segment(reserveId = null)))
        exact.read.reservationResults += reservations(ok.copy(roomId = segment().room.id))
        assertInstanceOf(AttendanceRunOutcome.CheckedIn::class.java, exact.advance(at(8,0)))
        noRemoteWrite(exact)
    }

    @Test
    fun expiredLocalReminderIsNotEvidenceOfSchoolNoShow() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(0))
        k.advance(at(8, 21))
        val state = k.attendance()!!
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, state.checkInStatus)
        assertNull(state.checkInRetryAt)
        k.advance(at(8, 22))
        assertEquals(1, k.read.reservationRequests.size)
        noRemoteWrite(k)
    }

    @Test
    fun cancelledCorruptAndOldSubmittedUnverifiedDoNotWrite() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(7))
        k.advance(at(8, 0))
        assertEquals(CheckInStatus.CHECK_IN_FAILED, k.attendance()!!.checkInStatus)
        assertTrue(k.attendance()!!.checkInDetail!!.contains("已取消"))
        assertEquals(SegmentStatus.CANCELLED, k.record()!!.segments.single().status)
        k.advance(at(12, 0))
        assertEquals(1, k.read.reservationRequests.size)
        val combined = kit(segments = listOf(segment(), segment(startMinute = 12*60, endMinute = 15*60, reserveId = "R-2")))
        combined.read.reservationResults += reservations(reservation(7))
        combined.advance(at(8,0))
        assertEquals(listOf(SegmentStatus.CANCELLED, SegmentStatus.RESERVED), combined.record()!!.segments.map { it.status })
        noRemoteWrite(combined)
        val broken = kit(ledgerRaw = "bad")
        assertInstanceOf(AttendanceRunOutcome.NeedsHuman::class.java, broken.advance(at(8, 0)))
        assertEquals(SeatNotificationKind.LEDGER_CORRUPT, broken.notifier.notifications.single().kind)
        assertEquals(0, broken.read.reservationRequests.size)
        val group = SeatAttendancePlanner.groups(listOf(segment())).single()
        val old = kit(attendance = listOf(SeatAttendanceRecord.of(group, CheckInStatus.CHECKED_IN_UNVERIFIED,
            CheckOutStatus.CHECKED_OUT_UNVERIFIED).copy(checkInRetryAt = at(8,0))))
        old.read.reservationResults += reservations(reservation(1))
        old.advance(at(8, 0))
        assertEquals(CheckInStatus.CHECKED_IN, old.attendance()!!.checkInStatus)
        listOf(k,broken,old).forEach(::noRemoteWrite)
    }

    @Test
    fun `跨日签退 核对校方已结束 不从结束状态反推到场`() = runTest {
        val booking = segment(startMinute = 21*60, endMinute = 1440, day = dayBefore)
        val k = kit(segments = listOf(booking), ledgerDate = dayBefore)
        k.read.reservationResults += reservations(reservation(2, day = dayBefore, startMinute = 21*60, endMinute = 1440), day = dayBefore)
        k.advance(at(0, 5))
        assertEquals(CheckOutStatus.CHECKED_OUT, k.attendance(dayBefore)!!.checkOutStatus)
        assertEquals(CheckInStatus.STATUS_UNKNOWN, k.attendance(dayBefore)!!.checkInStatus)
        assertEquals(1, k.read.reservationRequests.size)
        noRemoteWrite(k)
    }

    @Test
    fun sameSeatAndTimeDifferentRoomsCannotShareAttendanceEvenOnOldLedgers() = runTest {
        val a = segment()
        val b = a.copy(room = SeatRoom(999,"其它区域"), reserveId = "R-2")
        val legacy = SeatAttendanceRecord(date, a.seat, a.startMinute, a.endMinute, CheckInStatus.CHECKED_IN)
        val k = kit(segments = listOf(a,b), attendance = listOf(legacy))
        k.read.reservationResults += reservations(reservation(0).copy(roomId = a.room.id),
            reservation(1,id = "R-2").copy(roomId = b.room.id))
        k.advance(at(8, 0))
        val rec = k.record()!!
        val views = SeatAttendancePlanner.project(rec.segments, rec.attendance, at(8,0)).associateBy { it.roomId }
        assertEquals(CheckInStatus.CHECKED_IN, views[b.room.id]!!.checkInStatus)
        assertEquals(CheckInStatus.OFFICIAL_ACTION_REQUIRED, views[a.room.id]!!.checkInStatus)
        noRemoteWrite(k)
    }

    @Test
    fun adjacentIndependentOrdersDoNotInheritFirstCheckIn() = runTest {
        val second = segment(startMinute=12*60, endMinute=16*60, reserveId="R-2")
        val k = kit(segments=listOf(segment(), second))
        k.read.reservationResults += reservations(reservation(1),reservation(0, startMinute=12*60, endMinute=16*60, id="R-2"))
        k.advance(at(8,1))
        val rec = k.record()!!
        val views = SeatAttendancePlanner.project(rec.segments, rec.attendance, at(8,1))
        assertEquals(listOf(CheckInStatus.CHECKED_IN,CheckInStatus.NOT_YET_WINDOW),views.map { it.checkInStatus })
        noRemoteWrite(k)
    }

    @Test
    fun explicitOfficialRefreshCanDiscoverEarlySchoolChangeButNeverChecksIn() = runTest {
        val k = kit()
        k.read.reservationResults += reservations(reservation(7))
        OfficialSeatAttendance(k.read, SeatLedgerStore(k.ledger)) { }.refresh(at(7,0),date)
        assertEquals(SegmentStatus.CANCELLED,k.record()!!.segments.single().status)
        assertTrue(k.notifier.notifications.isEmpty())
        noRemoteWrite(k)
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
        val desk = DefaultSeatDesk(k.prefs,k.read,session,k.ledger,clock={at(8,0)})
        assertEquals(dayAfter, (desk.loadTodayResult() as SeatTodayResult.Present).record.date)
        assertEquals(date, (desk.loadResultFor(date) as SeatTodayResult.Present).record.date)
        assertEquals(SeatTodayResult.Missing, desk.loadResultFor(dayBefore))
    }
}
