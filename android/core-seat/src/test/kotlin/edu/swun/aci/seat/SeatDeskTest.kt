package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatDeskTest {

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

    private class FakeReadPort : SeatReadPort {
        val requests = mutableListOf<SeatDayRequest>()
        var result: SeatReadResult = SeatReadResult.TransportFailed("not configured")
        override suspend fun readDay(request: SeatDayRequest): SeatReadResult {
            requests += request
            return result
        }

        override suspend fun myReservations(date: LocalDate): SeatReservationsResult =
            SeatReservationsResult.Success(date, emptyList())
    }

    private class MemoryLedgerPort : SeatLedgerPort {
        private val records = mutableMapOf<LocalDate, String>()
        override fun readRaw(date: LocalDate): String? = records[date]
        override fun writeRaw(date: LocalDate, raw: String) { records[date] = raw }
    }

    private class FakeSessionPort(var hasCookie: Boolean = true) : ChaoxingSessionPort {
        var clearOutcome: ChaoxingClearOutcome = ChaoxingClearOutcome.Clean
        var clearCalls = 0
        override fun hasCookie(): Boolean = hasCookie
        override fun clear(): ChaoxingClearOutcome {
            clearCalls++
            return clearOutcome
        }
    }

    private val date = LocalDate.of(2026, 12, 29)
    private val clock = { LocalDateTime.of(2026, 12, 28, 9, 0) }

    private fun available(seat: String, from: Int, to: Int): SeatAvailability =
        SeatAvailability(seat, (from / 30 until to / 30).toSet())

    private fun desk(
        prefs: MemoryPreferencesPort = MemoryPreferencesPort(),
        read: FakeReadPort = FakeReadPort(),
        session: FakeSessionPort = FakeSessionPort(),
        ledger: MemoryLedgerPort = MemoryLedgerPort(),
    ): DefaultSeatDesk = DefaultSeatDesk(
        preferencesPort = prefs,
        readPort = read,
        session = session,
        ledgerPort = ledger,
        clock = clock,
    )

    private fun savedPreferences(): String = SeatPreferencesCodec.encode(
        SeatPreferences(
            enabled = true,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = listOf("002", "001"),
            studyPeriod = StudyPeriod(8 * 60, 18 * 60),
        ),
    )

    @Test
    fun `偏好缺失用默认_保存后可读回_损坏显式报错_重置回到缺失`() = runTest {
        val prefs = MemoryPreferencesPort(null)
        val d = desk(prefs = prefs)
        assertEquals(SeatPreferencesLoad.Missing, d.loadPreferences())

        val value = SeatPreferences(
            enabled = true,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = listOf("001", "010"),
            studyPeriod = StudyPeriod(8 * 60, 20 * 60),
        )
        assertEquals(SeatPreferencesSaveResult.Saved, d.savePreferences(value))
        assertEquals(SeatPreferencesLoad.Loaded(value), d.loadPreferences())

        prefs.raw = "{broken"
        assertTrue(d.loadPreferences() is SeatPreferencesLoad.Corrupt)

        d.resetPreferences()
        assertEquals(SeatPreferencesLoad.Missing, d.loadPreferences())
    }

    @Test
    fun `保存时拒绝非法座位号`() = runTest {
        val prefs = MemoryPreferencesPort(null)
        val d = desk(prefs = prefs)
        val result = d.savePreferences(
            SeatPreferences(
                room = SeatRooms.NAN_GUAN_2F_B,
                candidateSeats = listOf("1"),
                studyPeriod = StudyPeriod.DEFAULT,
            ),
        )
        val rejected = assertInstanceOf(SeatPreferencesSaveResult.Rejected::class.java, result)
        assertTrue(rejected.errors.contains(SeatPreferenceError.INVALID_SEAT_NUMBER))
        assertEquals(null, prefs.raw)
    }

    @Test
    fun `会话检查以实际只读请求为准`() = runTest {
        val read = FakeReadPort()
        val session = FakeSessionPort(hasCookie = false)
        val d = desk(read = read, session = session)
        assertEquals(SeatSessionState.NOT_LOGGED_IN, d.checkSession().state)
        assertTrue(read.requests.isEmpty())

        session.hasCookie = true
        read.result = SeatReadResult.Success(12611, date, emptyList())
        assertEquals(SeatSessionState.CONNECTED, d.checkSession().state)
        assertEquals(1, read.requests.size)
        assertEquals(listOf("001"), read.requests.first().candidateSeats)
        assertEquals(LocalDate.of(2026, 12, 28), read.requests.first().date)

        read.result = SeatReadResult.SessionExpired("超时")
        val expired = d.checkSession()
        assertEquals(SeatSessionState.EXPIRED, expired.state)
        assertEquals("超时", expired.detail)

        read.result = SeatReadResult.TransportFailed("断网")
        assertEquals(SeatSessionState.CHECK_FAILED, d.checkSession().state)
    }

    @Test
    fun `预览在未登录时不发查询_直接要求登录`() = runTest {
        val prefs = MemoryPreferencesPort(savedPreferences())
        val read = FakeReadPort()
        val d = desk(prefs = prefs, read = read, session = FakeSessionPort(hasCookie = false))
        val result = d.previewPlan()
        val required = assertInstanceOf(SeatPreviewResult.SessionRequired::class.java, result)
        assertEquals(SeatSessionState.NOT_LOGGED_IN, required.state)
        assertTrue(read.requests.isEmpty())
    }

    @Test
    fun `预览一次调用完成查余座与选座分段`() = runTest {
        val prefs = MemoryPreferencesPort(savedPreferences())
        val read = FakeReadPort().apply {
            result = SeatReadResult.Success(
                12611,
                date,
                listOf(
                    available("002", 8 * 60, 18 * 60),
                    available("001", 8 * 60, 18 * 60),
                ),
            )
        }
        val d = desk(prefs = prefs, read = read, session = FakeSessionPort(hasCookie = true))
        val result = d.previewPlan()
        val planned = assertInstanceOf(SeatPreviewResult.Planned::class.java, result)
        assertEquals(date, planned.date)
        assertEquals("002", planned.plan.seat)
        assertEquals(2, planned.plan.segments.size)
        assertTrue(planned.plan.uncovered.isEmpty())
        assertEquals(1, read.requests.size)
        assertEquals(12611, read.requests.first().roomId)
        assertEquals(listOf("002", "001"), read.requests.first().candidateSeats)
        // 缺省日期是下一次 18:00 开放对应的预约日（12-28 09:00 → 12-29）
        assertEquals(date, read.requests.first().date)
    }

    @Test
    fun `预览可指定日期且对无可用座位与查询失败给出明确结果`() = runTest {
        val prefs = MemoryPreferencesPort(savedPreferences())
        val read = FakeReadPort()
        val d = desk(prefs = prefs, read = read, session = FakeSessionPort(hasCookie = true))

        val explicitDate = LocalDate.of(2027, 1, 5)
        read.result = SeatReadResult.Success(12611, explicitDate, emptyList())
        val noSeat = assertInstanceOf(SeatPreviewResult.NoUsableSeat::class.java, d.previewPlan(explicitDate))
        assertEquals(explicitDate, noSeat.date)
        assertEquals(explicitDate, read.requests.last().date)

        read.result = SeatReadResult.BusinessError("500", "系统繁忙")
        val business = assertInstanceOf(SeatPreviewResult.QueryFailed::class.java, d.previewPlan())
        assertTrue(business.message.contains("系统繁忙"))

        read.result = SeatReadResult.TransportFailed("断网")
        assertInstanceOf(SeatPreviewResult.QueryFailed::class.java, d.previewPlan())

        read.result = SeatReadResult.SessionExpired("已过期")
        val expired = assertInstanceOf(SeatPreviewResult.SessionRequired::class.java, d.previewPlan())
        assertEquals(SeatSessionState.EXPIRED, expired.state)
    }

    @Test
    fun `偏好无效或损坏时预览返回明确原因`() = runTest {
        val emptyCandidates = MemoryPreferencesPort(
            SeatPreferencesCodec.encode(
                SeatPreferences(
                    room = SeatRooms.NAN_GUAN_2F_B,
                    candidateSeats = emptyList(),
                    studyPeriod = StudyPeriod.DEFAULT,
                ),
            ),
        )
        val read = FakeReadPort()
        val invalid = desk(prefs = emptyCandidates, read = read)
            .previewPlan()
        val invalidResult = assertInstanceOf(SeatPreviewResult.InvalidPreferences::class.java, invalid)
        assertTrue(invalidResult.errors.contains(SeatPreferenceError.EMPTY_CANDIDATES))
        assertTrue(read.requests.isEmpty())

        val corrupt = desk(prefs = MemoryPreferencesPort("{broken"))
            .previewPlan()
        assertInstanceOf(SeatPreviewResult.CorruptPreferences::class.java, corrupt)
    }

    @Test
    fun `退出超星只委托会话端口_登录入口与开放提示来自注入时钟`() = runTest {
        val session = FakeSessionPort(hasCookie = true).apply {
            clearOutcome = ChaoxingClearOutcome.Residual(setOf("UID"))
        }
        val d = desk(session = session)
        assertEquals(ChaoxingClearOutcome.Residual(setOf("UID")), d.signOutChaoxing())
        assertEquals(1, session.clearCalls)

        assertEquals(
            "https://unified-auth.chaoxing.com/login_auth/v2/swun/init?refer=" +
                "https%3A%2F%2Foffice.chaoxing.com%2Ffront%2Fapps%2Fseat%2Fselect%3Fid%3D12611%26day%3D2026-12-29",
            d.loginEntryUrl(),
        )
        assertEquals("今天 18:00 开放明天（12-29）的预约", d.nextOpeningHint())
        assertFalse(d.nextOpeningHint().contains("2026"))
    }

    @Test
    fun `今日结果区分缺失_损坏与最近一次记录`() = runTest {
        val ledger = MemoryLedgerPort()
        val d = desk(ledger = ledger)
        assertEquals(SeatTodayResult.Missing, d.loadTodayResult())

        val record = SeatLedgerRecord(
            date = date,
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            studyPeriod = StudyPeriod.DEFAULT,
            segments = emptyList(),
            uncovered = emptyList(),
            status = SeatLedgerRunStatus.SUCCESS,
            completed = true,
            updatedAt = LocalDateTime.of(2026, 12, 28, 18, 1),
        )
        ledger.writeRaw(date, SeatLedgerCodec.encode(record))
        val present = d.loadTodayResult()
        assertInstanceOf(SeatTodayResult.Present::class.java, present)
        assertEquals(record, (present as SeatTodayResult.Present).record)

        ledger.writeRaw(date, "{broken")
        assertInstanceOf(SeatTodayResult.Corrupt::class.java, d.loadTodayResult())
    }

    @Test
    fun `签到状态投影区分缺失_损坏并展示连续组状态与下一次动作`() = runTest {
        val ledger = MemoryLedgerPort()
        val d = desk(ledger = ledger)
        assertEquals(SeatAttendanceStatus.Missing, d.loadAttendanceStatus())

        val reserved = ReservationSegment(
            date = date,
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            startMinute = 8 * 60,
            endMinute = 12 * 60,
            reserveId = "R-1",
            status = SegmentStatus.RESERVED,
        )
        val record = SeatLedgerRecord(
            date = date,
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            studyPeriod = StudyPeriod.DEFAULT,
            segments = listOf(reserved),
            status = SeatLedgerRunStatus.SUCCESS,
            completed = true,
            updatedAt = LocalDateTime.of(2026, 12, 28, 18, 1),
        )
        ledger.writeRaw(date, SeatLedgerCodec.encode(record))
        val present = assertInstanceOf(SeatAttendanceStatus.Present::class.java, d.loadAttendanceStatus())
        val view = present.groups.first()
        assertEquals("08:00–12:00", view.timeRangeText)
        assertEquals("待履约", view.statusLabel)
        assertTrue(view.nextActionText!!.contains("自动签到"))
        assertTrue(view.nextActionText!!.contains("07:40"))
        assertFalse(view.canCheckInNow)

        ledger.writeRaw(date, "{broken")
        assertInstanceOf(SeatAttendanceStatus.Corrupt::class.java, d.loadAttendanceStatus())
    }
}
