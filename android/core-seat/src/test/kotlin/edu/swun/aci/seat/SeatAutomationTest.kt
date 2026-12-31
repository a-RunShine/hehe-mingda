package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatAutomationTest {

    private val runNow = LocalDateTime.of(2026, 12, 28, 18, 0, 0)
    private val targetDate = LocalDate.of(2026, 12, 29)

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
        val readRequests = mutableListOf<SeatDayRequest>()
        val reservationRequests = mutableListOf<LocalDate>()
        val readResults = ArrayDeque<SeatReadResult>()
        val reservationResults = ArrayDeque<SeatReservationsResult>()
        var quotaResult: SeatReservationsResult? = null
        val quotaResults = ArrayDeque<SeatReservationsResult>()
        override suspend fun reservationsForQuota(date: LocalDate): SeatReservationsResult =
            quotaResults.removeFirstOrNull() ?: quotaResult ?: SeatReservationsResult.Success(date, emptyList())
        override suspend fun readDay(request: SeatDayRequest): SeatReadResult {
            readRequests += request
            return readResults.removeFirstOrNull() ?: SeatReadResult.TransportFailed("unexpected readDay")
        }
        override suspend fun myReservations(date: LocalDate): SeatReservationsResult {
            reservationRequests += date
            return reservationResults.removeFirstOrNull()
                ?: SeatReservationsResult.Success(date, emptyList())
        }
    }

    private class FakeWritePort : SeatWritePort {
        val reserveCalls = mutableListOf<ReservationSegment>()
        val reserveResults = ArrayDeque<SeatWriteResult>()
        var otherCalls = 0
        override suspend fun reserve(segment: ReservationSegment): SeatWriteResult {
            reserveCalls += segment
            return reserveResults.removeFirstOrNull()
                ?: SeatWriteResult.BusinessError(null, "unexpected reserve")
        }
        override suspend fun cancel(reserveId: String): SeatWriteResult {
            otherCalls += 1
            return SeatWriteResult.Ok(null)
        }
        override suspend fun checkIn(segment: ReservationSegment): SeatWriteResult {
            otherCalls += 1
            return SeatWriteResult.BusinessError("NOT_IMPLEMENTED", "阶段 3")
        }
        override suspend fun checkOut(segment: ReservationSegment): SeatWriteResult {
            otherCalls += 1
            return SeatWriteResult.BusinessError("NOT_IMPLEMENTED", "阶段 3")
        }
    }

    private class RecordingNotifier : SeatNotifier {
        val notifications = mutableListOf<SeatNotification>()
        override suspend fun notify(notification: SeatNotification) {
            notifications += notification
        }
    }

    private class MutableClock(var now: LocalDateTime) {
        fun advanceMillis(millis: Long) {
            now = now.plusNanos(millis * 1_000_000L)
        }
    }

    private fun prefs(
        enabled: Boolean = true,
        candidates: List<String> = listOf("002", "001"),
        startMinute: Int = 8 * 60,
        endMinute: Int = 18 * 60,
    ): String = SeatPreferencesCodec.encode(
        SeatPreferences(
            enabled = enabled,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = candidates,
            studyPeriod = StudyPeriod(startMinute, endMinute),
        ),
    )

    private fun available(seat: String, fromMinute: Int = 8 * 60, toMinute: Int = 18 * 60): SeatAvailability =
        SeatAvailability(seat, (fromMinute / 30 until toMinute / 30).toSet())

    private fun fullDay(seat: String): SeatAvailability = SeatAvailability.allDay(seat)

    private class Kit(
        val prefs: MemoryPreferencesPort,
        val ledger: MemoryLedgerPort,
        val read: FakeReadPort,
        val write: FakeWritePort,
        val notifier: RecordingNotifier,
        val clock: MutableClock,
        val automation: DefaultSeatAutomation,
    )

    private fun kit(
        now: LocalDateTime = runNow,
        prefsRaw: String? = prefs(candidates = listOf("002", "001"), endMinute = 12 * 60),
        ledgerRaw: String? = null,
    ): Kit {
        val prefsPort = MemoryPreferencesPort(prefsRaw)
        val ledgerPort = MemoryLedgerPort().also { port ->
            if (ledgerRaw != null) port.map[targetDate] = ledgerRaw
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
            sleeper = { millis -> clock.advanceMillis(millis) },
        )
        return Kit(prefsPort, ledgerPort, read, write, notifier, clock, automation)
    }

    private fun reservation(id: String, seat: String, startMinute: Int, endMinute: Int): SeatReservationRecord =
        SeatReservationRecord(id, seat, startMinute, endMinute, targetDate, SeatReservationRecord.STATUS_PENDING, 12611)

    @Test
    fun `学习通另有3笔有效预约时只提交一段并保留额度缺口`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("002"), endMinute = 18 * 60))
        val external = (1..3).map { n ->
            reservation("EX-$n", "001", n * 30, (n + 1) * 30)
                .copy(status = SeatReservationRecord.STATUS_PENDING, roomId = 12611)
        }
        k.read.quotaResult = SeatReservationsResult.Success(targetDate, external)
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("002")))
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        k.write.reserveResults += SeatWriteResult.Ok("R-2")
        val outcome = assertInstanceOf(BookingRunOutcome.Planned::class.java, k.automation.runBooking(runNow))
        assertEquals(listOf(480 to 840), k.write.reserveCalls.map { it.startMinute to it.endMinute })
        assertTrue(outcome.plan.uncovered.any { it.reason == UncoveredReason.OVER_SEGMENT_LIMIT && it.startMinute == 840 })
    }

    @Test
    fun `学习通列表缺日期状态或分页完整性和网络失败都不能继续提交`() = runTest {
        val row = reservation("EX", "001", 480, 540).copy(status = null)
        val unknowns = listOf(
            SeatReservationsResult.Success(targetDate, listOf(row)),
            SeatReservationsResult.Success(targetDate, listOf(row.copy(date = null, status = SeatReservationRecord.STATUS_PENDING))),
            SeatReservationsResult.Success(targetDate, emptyList(), completePage = false),
            SeatReservationsResult.TransportFailed("network"),
        )
        for (unknown in unknowns) {
            val k = kit()
            k.read.quotaResult = unknown
            val outcome = assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, k.automation.runBooking(runNow))
            assertTrue(outcome.reason.contains("额度未核实"))
            assertTrue(k.write.reserveCalls.isEmpty())
            assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)
        }
    }

    @Test
    fun `第一段成功后外部新增订单耗尽额度时停止后续写且保留首段`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("002"), endMinute = 18 * 60))
        val external = (1..3).map { n ->
            reservation("EX-$n", "001", n * 30, (n + 1) * 30)
                .copy(status = SeatReservationRecord.STATUS_PENDING, roomId = 12611)
        }
        k.read.quotaResults += SeatReservationsResult.Success(targetDate, external.take(2))
        k.read.quotaResults += SeatReservationsResult.Success(targetDate, external.take(2))
        k.read.quotaResult = SeatReservationsResult.Success(targetDate, external)
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("002")))
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, k.automation.runBooking(runNow))
        assertEquals(1, k.write.reserveCalls.size)
        val recorded = k.ledger.load(targetDate)!!
        assertEquals("R-1", recorded.segments.first().reserveId)
        assertEquals(SegmentStatus.RESERVED, recorded.segments.first().status)
        assertEquals(listOf("08:00–14:00"), k.notifier.notifications.last().reservedTimes)
    }

    @Test
    fun `手动确认前已被学习通占用额度时拒绝整份超额计划`() = runTest {
        val k = kit()
        val row = (1..3).map { n ->
            reservation("EX-$n", "001", n * 30, (n + 1) * 30)
                .copy(status = SeatReservationRecord.STATUS_PENDING, roomId = 12611)
        }
        k.read.quotaResult = SeatReservationsResult.Success(targetDate, row)
        val room = SeatRooms.NAN_GUAN_2F_B
        val plan = DayPlan(targetDate, room, "002", StudyPeriod(480, 960), listOf(
            ReservationSegment(targetDate, room, "002", 480, 840),
            ReservationSegment(targetDate, room, "002", 840, 960),
        ), emptyList())
        val result = assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, k.automation.submitConfirmedPlan(plan, runNow))
        assertTrue(result.reason.contains("额度"))
        assertTrue(k.write.reserveCalls.isEmpty())
        assertTrue(k.ledger.map.isEmpty())
    }

    @Test
    fun `开关关闭时不查询不提交不通知`() = runTest {
        val k = kit(prefsRaw = prefs(enabled = false))
        val outcome = k.automation.runBooking(runNow)
        assertEquals(BookingRunOutcome.Disabled(targetDate), outcome)
        assertTrue(k.read.readRequests.isEmpty())
        assertTrue(k.write.reserveCalls.isEmpty())
        assertTrue(k.notifier.notifications.isEmpty())
        assertTrue(k.ledger.map.isEmpty())
    }

    @Test
    fun `18点运行目标日为次日_全流程成功走安静结果通知且保留前导零`() = runTest {
        val k = kit(
            prefsRaw = prefs(candidates = listOf("002"), endMinute = 18 * 60),
        )
        k.read.readResults += SeatReadResult.Success(
            12611,
            targetDate,
            listOf(available("002", 8 * 60, 18 * 60)),
        )
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        k.write.reserveResults += SeatWriteResult.Ok("R-2")
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(targetDate, planned.date)
        assertEquals("002", planned.plan.seat)
        assertEquals(2, planned.plan.segments.size)
        assertEquals(listOf(8 * 60, 14 * 60), planned.plan.segments.map { it.startMinute })
        assertEquals(listOf("R-1", "R-2"), planned.plan.segments.map { it.reserveId })
        assertTrue(planned.plan.segments.all { it.status == SegmentStatus.RESERVED })
        assertEquals(targetDate, k.read.readRequests.single().date)
        assertEquals(listOf("002"), k.read.readRequests.single().candidateSeats)

        val record = k.ledger.load(targetDate)!!
        assertTrue(record.completed)
        assertEquals(SeatLedgerRunStatus.SUCCESS, record.status)
        assertEquals(2, record.segments.size)
        assertTrue(record.attempts.any { it.outcome == SeatAttemptOutcome.SUBMITTED && it.reserveId == "R-1" })

        assertEquals(1, k.notifier.notifications.size)
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.SUCCESS, n.kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, n.priority)
        assertEquals("002", n.seat)
        assertTrue(n.title.contains("002 号"))
        assertTrue(n.body.contains("12 月 29 日"))
        assertTrue(n.body.contains("08:00–14:00"))
        assertTrue(n.body.contains("14:00–18:00"))
        assertEquals(listOf("08:00–14:00", "14:00–18:00"), n.reservedTimes)
    }

    @Test
    fun `超过6小时按时间顺序拆成多段逐段提交`() = runTest {
        val k = kit(
            prefsRaw = prefs(candidates = listOf("001"), startMinute = 8 * 60, endMinute = 24 * 60),
        )
        k.read.readResults += SeatReadResult.Success(
            12611,
            targetDate,
            listOf(fullDay("001")),
        )
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        k.write.reserveResults += SeatWriteResult.Ok("R-2")
        k.write.reserveResults += SeatWriteResult.Ok("R-3")
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(
            listOf(8 * 60 to 14 * 60, 14 * 60 to 20 * 60, 20 * 60 to 24 * 60),
            planned.plan.segments.map { it.startMinute to it.endMinute },
        )
        assertEquals(
            listOf(8 * 60, 14 * 60, 20 * 60),
            k.write.reserveCalls.map { it.startMinute },
        )
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `提交成功无reserveId时用预约列表核验补全`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.Ok(null)
        k.read.reservationResults += SeatReservationsResult.Success(
            targetDate,
            listOf(reservation("R-LIST", "001", 8 * 60, 12 * 60)),
        )
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals("R-LIST", planned.plan.segments.single().reserveId)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments.single().status)
        assertEquals(1, k.write.reserveCalls.size)
        assertEquals(1, k.read.reservationRequests.size)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `真实写适配器成功响应无seatReserve_id时仍成功并由预约列表补全`() = runTest {
        val prefsPort = MemoryPreferencesPort(prefs(candidates = listOf("001"), endMinute = 12 * 60))
        val ledgerPort = MemoryLedgerPort()
        val read = FakeReadPort().apply {
            readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
            reservationResults += SeatReservationsResult.Success(
                targetDate,
                listOf(reservation("R-LIST-END2END", "001", 8 * 60, 12 * 60)),
            )
        }
        val legacyPage = "<html><script>var c = { token: 'legacy-token-001' };</script></html>"
        val transport = SeatHttpTransport { request ->
            when {
                request.url.contains("/front/apps/seat/select") -> SeatHttpResponse(200, legacyPage)
                request.url.contains("/data/apps/seat/submit") ->
                    SeatHttpResponse(200, """{"success":true,"data":{}}""")
                else -> SeatHttpResponse(404, "")
            }
        }
        val notifier = RecordingNotifier()
        val clock = MutableClock(runNow)
        val automation = DefaultSeatAutomation(
            preferencesPort = prefsPort,
            readPort = read,
            writePort = ChaoxingSeatWriteAdapter(
                cookieHeader = { "UID=secret" },
                http = transport,
            ),
            ledgerPort = ledgerPort,
            notifier = notifier,
            clock = { clock.now },
            sleeper = { millis -> clock.advanceMillis(millis) },
        )
        val outcome = automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments.single().status)
        assertEquals("R-LIST-END2END", planned.plan.segments.single().reserveId)
        val record = ledgerPort.load(targetDate)!!
        assertTrue(record.completed)
        assertEquals(SeatLedgerRunStatus.SUCCESS, record.status)
        assertEquals("R-LIST-END2END", record.segments.single().reserveId)
        assertEquals(SeatNotificationKind.SUCCESS, notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, notifier.notifications.single().priority)
    }

    @Test
    fun `提交超时先查预约列表核验已存在_不重复提交`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.TransportFailed("读取超时")
        k.read.reservationResults += SeatReservationsResult.Success(
            targetDate,
            listOf(reservation("R-FOUND", "001", 8 * 60, 12 * 60)),
        )
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals("R-FOUND", planned.plan.segments.single().reserveId)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments.single().status)
        assertEquals(1, k.write.reserveCalls.size)
        assertEquals(1, k.read.reservationRequests.size)
        assertEquals(SeatNotificationKind.SUCCESS, k.notifier.notifications.single().kind)
    }

    @Test
    fun `提交超时核验确认未创建_最多补提一次`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.TransportFailed("超时")
        k.write.reserveResults += SeatWriteResult.Ok("R-RETRY")
        k.read.reservationResults += SeatReservationsResult.Success(targetDate, emptyList())
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments.single().status)
        assertEquals(2, k.write.reserveCalls.size)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `两次超时都确认未创建_标记失败而不是继续重提`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.TransportFailed("超时1")
        k.write.reserveResults += SeatWriteResult.TransportFailed("超时2")
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(SegmentStatus.FAILED, planned.plan.segments.single().status)
        assertEquals(2, k.write.reserveCalls.size)
        assertEquals(SeatLedgerRunStatus.FAILED, k.ledger.load(targetDate)!!.status)
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.FAILED, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
        assertTrue(n.title.contains("没抢到"))
    }

    @Test
    fun `超时后无法确认服务端状态_保留待核验并发高优通知`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.TransportFailed("timeout")
        k.read.reservationResults += SeatReservationsResult.TransportFailed("断网")
        val outcome = k.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, outcome)
        val record = k.ledger.load(targetDate)!!
        assertEquals(SegmentStatus.RESERVED_UNVERIFIED, record.segments.single().status)
        assertFalse(record.completed)
        assertEquals(1, k.write.reserveCalls.size)
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.PENDING_VERIFY, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
        assertTrue(n.title.contains("待核验"))
    }

    @Test
    fun `首段座位被占时按候选顺序换下一个座位并重算计划`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("002", "001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(
            12611,
            targetDate,
            listOf(fullDay("002"), fullDay("001")),
        )
        k.write.reserveResults += SeatWriteResult.BusinessError(null, "该座位已被占用")
        k.write.reserveResults += SeatWriteResult.Ok("R-001")
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals("001", planned.plan.seat)
        assertEquals("001", k.ledger.load(targetDate)!!.seat)
        assertEquals(listOf("002", "001"), k.write.reserveCalls.map { it.seat })
        assertEquals(SeatNotificationKind.SUCCESS, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `已有成功段后座位被占不换座_保留部分成功`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("002", "001"), endMinute = 18 * 60))
        k.read.readResults += SeatReadResult.Success(
            12611,
            targetDate,
            listOf(available("002", 8 * 60, 18 * 60), available("001", 8 * 60, 18 * 60)),
        )
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        k.write.reserveResults += SeatWriteResult.BusinessError(null, "该座位已被占用")
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals("002", planned.plan.seat)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments[0].status)
        assertEquals("R-1", planned.plan.segments[0].reserveId)
        assertEquals(SegmentStatus.FAILED, planned.plan.segments[1].status)
        assertEquals(listOf("002", "002"), k.write.reserveCalls.map { it.seat })
        val record = k.ledger.load(targetDate)!!
        assertEquals(SeatLedgerRunStatus.PARTIAL, record.status)
        assertEquals(listOf("14:00–18:00"), record.uncovered.map { it.timeRangeText })
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.PARTIAL, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
        assertTrue(n.body.contains("08:00–14:00"))
        assertTrue(n.body.contains("14:00–18:00"))
    }

    @Test
    fun `规则上限拒绝标记失败并停止继续提交`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 18 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.BusinessError(null, "超过每日最多4次预约上限")
        val outcome = k.automation.runBooking(runNow)
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertTrue(planned.plan.segments.all { it.status == SegmentStatus.FAILED })
        assertEquals(1, k.write.reserveCalls.size)
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.FAILED, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
        assertTrue(n.body.contains("上限"))
    }

    @Test
    fun `查询与提交会话过期分别转高优通知且保留已成功段`() = runTest {
        val queryKit = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        queryKit.read.readResults += SeatReadResult.SessionExpired("超星登录已过期")
        val queryOutcome = queryKit.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, queryOutcome)
        assertEquals(SeatNotificationKind.SESSION_EXPIRED, queryKit.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, queryKit.notifier.notifications.single().priority)
        assertTrue(queryKit.write.reserveCalls.isEmpty())

        val submitKit = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 18 * 60))
        submitKit.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        submitKit.write.reserveResults += SeatWriteResult.Ok("R-1")
        submitKit.write.reserveResults += SeatWriteResult.SessionExpired("会话失效")
        val outcome = submitKit.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, outcome)
        val record = submitKit.ledger.load(targetDate)!!
        assertEquals(SegmentStatus.RESERVED, record.segments[0].status)
        assertEquals("R-1", record.segments[0].reserveId)
        assertEquals(SegmentStatus.PLANNED, record.segments[1].status)
        assertFalse(record.completed)
        val n = submitKit.notifier.notifications.single()
        assertEquals(SeatNotificationKind.SESSION_EXPIRED, n.kind)
        assertTrue(n.body.contains("08:00–14:00"))
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
    }

    @Test
    fun `风控或验证码立即停止本轮_保留已成功段并转人工`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 18 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        k.write.reserveResults += SeatWriteResult.NeedsHuman(null, "需要验证码")
        val outcome = k.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, outcome)
        val record = k.ledger.load(targetDate)!!
        assertEquals(SegmentStatus.RESERVED, record.segments[0].status)
        assertEquals("R-1", record.segments[0].reserveId)
        assertEquals(SegmentStatus.FAILED, record.segments[1].status)
        assertTrue(record.completed)
        assertEquals(2, k.write.reserveCalls.size)
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.RISK_BLOCKED, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
        assertTrue(n.reservedTimes.contains("08:00–14:00"))
    }

    @Test
    fun `18点查询未就绪在窗口内秒级重试_截止由注入时钟控制`() = runTest {
        val start = LocalDateTime.of(2026, 12, 28, 18, 0, 30)
        val k = kit(now = start, prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.TransportFailed("数据未就绪")
        k.read.readResults += SeatReadResult.BusinessError("500", "系统繁忙")
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        val outcome = k.automation.runBooking(start)
        assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(3, k.read.readRequests.size)
        assertEquals(start.plusSeconds(2), k.clock.now)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `18点后超过重试窗口不再重试_直接报查询失败`() = runTest {
        val late = LocalDateTime.of(2026, 12, 28, 18, 3, 5)
        val k = kit(now = late, prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.BusinessError("500", "系统繁忙")
        val outcome = k.automation.runBooking(late)
        assertInstanceOf(BookingRunOutcome.QueryFailed::class.java, outcome)
        assertEquals(1, k.read.readRequests.size)
        assertEquals(late, k.clock.now)
        assertTrue(k.write.reserveCalls.isEmpty())
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.QUERY_FAILED, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
    }

    @Test
    fun `重试到截止时刻即停`() = runTest {
        val start = LocalDateTime.of(2026, 12, 28, 18, 2, 59)
        val k = kit(now = start, prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.TransportFailed("未就绪")
        k.read.readResults += SeatReadResult.TransportFailed("未就绪")
        val outcome = k.automation.runBooking(start)
        assertInstanceOf(BookingRunOutcome.QueryFailed::class.java, outcome)
        assertEquals(2, k.read.readRequests.size)
        assertEquals(LocalDateTime.of(2026, 12, 28, 18, 3, 0), k.clock.now)
    }

    @Test
    fun `非18点误触发按now正常处理且不进入重试等待`() = runTest {
        val morning = LocalDateTime.of(2026, 12, 28, 10, 30, 0)
        val k = kit(now = morning, prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        val outcome = k.automation.runBooking(morning)
        assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(targetDate, k.read.readRequests.single().date)
        assertEquals(morning, k.clock.now)

        val failing = kit(now = morning, prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        failing.read.readResults += SeatReadResult.TransportFailed("断网")
        val failed = failing.automation.runBooking(morning)
        assertInstanceOf(BookingRunOutcome.QueryFailed::class.java, failed)
        assertEquals(1, failing.read.readRequests.size)
        assertEquals(morning, failing.clock.now)
    }

    @Test
    fun `账本损坏停止自动写操作并作为NeedsHuman`() = runTest {
        val k = kit(ledgerRaw = "{broken")
        val outcome = k.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, outcome)
        assertTrue(k.read.readRequests.isEmpty())
        assertTrue(k.write.reserveCalls.isEmpty())
        assertEquals(0, k.ledger.writes)
        assertEquals("{broken", k.ledger.map[targetDate])
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.LEDGER_CORRUPT, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
    }

    @Test
    fun `偏好损坏时不查询不提交并转人工`() = runTest {
        val k = kit(prefsRaw = "{broken")
        val outcome = k.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, outcome)
        assertTrue(k.read.readRequests.isEmpty())
        assertTrue(k.write.reserveCalls.isEmpty())
        assertEquals(SeatNotificationKind.PREFERENCES_CORRUPT, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `同一目标日成功后再调用不重复查询提交也不重复通知`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, listOf(fullDay("001")))
        k.write.reserveResults += SeatWriteResult.Ok("R-1")
        val first = k.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.Planned::class.java, first)
        val readCount = k.read.readRequests.size
        val reserveCount = k.write.reserveCalls.size
        val notifyCount = k.notifier.notifications.size

        val second = k.automation.runBooking(runNow.plusMinutes(1))
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, second)
        assertEquals("001", planned.plan.seat)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments.single().status)
        assertEquals(readCount, k.read.readRequests.size)
        assertEquals(reserveCount, k.write.reserveCalls.size)
        assertEquals(notifyCount, k.notifier.notifications.size)
    }

    @Test
    fun `待核验段重入时先核验_已存在则落已预约且不再提交`() = runTest {
        val pending = SeatLedgerRecord(
            date = targetDate,
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            studyPeriod = StudyPeriod(8 * 60, 12 * 60),
            segments = listOf(
                ReservationSegment(
                    date = targetDate,
                    room = SeatRooms.NAN_GUAN_2F_B,
                    seat = "001",
                    startMinute = 8 * 60,
                    endMinute = 12 * 60,
                    status = SegmentStatus.RESERVED_UNVERIFIED,
                ),
            ),
            attempts = listOf(
                SeatSubmitAttempt(
                    at = runNow,
                    seat = "001",
                    startMinute = 8 * 60,
                    endMinute = 12 * 60,
                    outcome = SeatAttemptOutcome.TRANSPORT_FAILED,
                    detail = "timeout",
                ),
            ),
            completed = false,
            updatedAt = runNow,
        )
        val k = kit(
            prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60),
            ledgerRaw = SeatLedgerCodec.encode(pending),
        )
        k.read.reservationResults += SeatReservationsResult.Success(
            targetDate,
            listOf(reservation("R-VERIFIED", "001", 8 * 60, 12 * 60)),
        )
        val outcome = k.automation.runBooking(runNow.plusMinutes(1))
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments.single().status)
        assertEquals("R-VERIFIED", planned.plan.segments.single().reserveId)
        assertTrue(k.write.reserveCalls.isEmpty())
        assertTrue(k.read.readRequests.isEmpty())
        assertEquals(SeatNotificationKind.SUCCESS, k.notifier.notifications.single().kind)
        assertEquals(SeatNotificationPriority.QUIET_RESULT, k.notifier.notifications.single().priority)
    }

    @Test
    fun `中断后从账本恢复_已成功段不再提交只补剩余段`() = runTest {
        val partially = SeatLedgerRecord(
            date = targetDate,
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            studyPeriod = StudyPeriod(8 * 60, 18 * 60),
            segments = listOf(
                ReservationSegment(
                    date = targetDate,
                    room = SeatRooms.NAN_GUAN_2F_B,
                    seat = "001",
                    startMinute = 8 * 60,
                    endMinute = 14 * 60,
                    reserveId = "R-1",
                    status = SegmentStatus.RESERVED,
                ),
                ReservationSegment(
                    date = targetDate,
                    room = SeatRooms.NAN_GUAN_2F_B,
                    seat = "001",
                    startMinute = 14 * 60,
                    endMinute = 18 * 60,
                    status = SegmentStatus.PLANNED,
                ),
            ),
            attempts = listOf(
                SeatSubmitAttempt(
                    at = runNow,
                    seat = "001",
                    startMinute = 8 * 60,
                    endMinute = 14 * 60,
                    outcome = SeatAttemptOutcome.SUBMITTED,
                    reserveId = "R-1",
                ),
            ),
            completed = false,
            updatedAt = runNow,
        )
        val k = kit(
            prefsRaw = prefs(candidates = listOf("001"), endMinute = 18 * 60),
            ledgerRaw = SeatLedgerCodec.encode(partially),
        )
        k.write.reserveResults += SeatWriteResult.Ok("R-2")
        val outcome = k.automation.runBooking(runNow.plusSeconds(30))
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals("R-1", planned.plan.segments[0].reserveId)
        assertEquals("R-2", planned.plan.segments[1].reserveId)
        assertEquals(1, k.write.reserveCalls.size)
        assertEquals(14 * 60, k.write.reserveCalls.single().startMinute)
        assertTrue(k.read.readRequests.isEmpty())
        assertEquals(SeatNotificationKind.SUCCESS, k.notifier.notifications.single().kind)
    }

    @Test
    fun `没有可用座位时通知没抢到并记录可重入`() = runTest {
        val k = kit(prefsRaw = prefs(candidates = listOf("001"), endMinute = 12 * 60))
        k.read.readResults += SeatReadResult.Success(12611, targetDate, emptyList())
        val outcome = k.automation.runBooking(runNow)
        assertInstanceOf(BookingRunOutcome.NoSeat::class.java, outcome)
        val n = k.notifier.notifications.single()
        assertEquals(SeatNotificationKind.NO_SEAT, n.kind)
        assertEquals(SeatNotificationPriority.HIGH_ALERT, n.priority)
        assertTrue(n.title.contains("没抢到"))
        val record = k.ledger.load(targetDate)!!
        assertTrue(record.completed)
        assertEquals(SeatLedgerRunStatus.NO_SEAT, record.status)

        val again = k.automation.runBooking(runNow.plusMinutes(1))
        assertInstanceOf(BookingRunOutcome.NoSeat::class.java, again)
        assertEquals(1, k.read.readRequests.size)
        assertEquals(1, k.notifier.notifications.size)
    }

    @Test
    fun `没有预约账本时签到签退推进返回空闲且不读写任何东西`() = runTest {
        val k = kit()
        val outcome = k.automation.advanceAttendance(runNow)
        assertInstanceOf(AttendanceRunOutcome.Idle::class.java, outcome)
        assertTrue(k.write.reserveCalls.isEmpty())
        assertEquals(0, k.write.otherCalls)
        assertNull(k.ledger.load(targetDate))
        assertTrue(k.notifier.notifications.isEmpty())
    }
}
