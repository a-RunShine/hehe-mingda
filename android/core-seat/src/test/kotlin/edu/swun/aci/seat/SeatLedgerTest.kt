package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatLedgerTest {

    private val date = LocalDate.of(2026, 12, 29)
    private val now = LocalDateTime.of(2026, 12, 28, 18, 0, 5)

    private fun record(): SeatLedgerRecord = SeatLedgerRecord(
        date = date,
        room = SeatRooms.NAN_GUAN_2F_B,
        seat = "001",
        studyPeriod = StudyPeriod(8 * 60, 14 * 60),
        segments = listOf(
            ReservationSegment(
                date = date,
                room = SeatRooms.NAN_GUAN_2F_B,
                seat = "001",
                startMinute = 8 * 60,
                endMinute = 14 * 60,
                reserveId = "R-0001",
                status = SegmentStatus.RESERVED,
            ),
        ),
        uncovered = emptyList(),
        attempts = listOf(
            SeatSubmitAttempt(
                at = now,
                seat = "001",
                startMinute = 8 * 60,
                endMinute = 14 * 60,
                outcome = SeatAttemptOutcome.SUBMITTED,
                reserveId = "R-0001",
            ),
        ),
        status = SeatLedgerRunStatus.SUCCESS,
        message = "已预约全部时段",
        completed = true,
        updatedAt = now,
    )

    @Test
    fun `账本缺失与损坏严格区分`() {
        assertEquals(SeatLedgerLoad.Missing, SeatLedgerCodec.decode(null))
        assertTrue(SeatLedgerCodec.decode("") is SeatLedgerLoad.Corrupt)
        assertTrue(SeatLedgerCodec.decode("   ") is SeatLedgerLoad.Corrupt)
        assertTrue(SeatLedgerCodec.decode("{not json") is SeatLedgerLoad.Corrupt)
        assertTrue(SeatLedgerCodec.decode("{}") is SeatLedgerLoad.Corrupt)
        assertTrue(SeatLedgerCodec.decode("[]") is SeatLedgerLoad.Corrupt)
    }

    @Test
    fun `账本往返保留状态_reserveId_尝试与未覆盖`() {
        val original = record().copy(
            uncovered = listOf(UncoveredInterval(12 * 60, 14 * 60, UncoveredReason.BOOKING_FAILED)),
            segments = record().segments + ReservationSegment(
                date = date,
                room = SeatRooms.NAN_GUAN_2F_B,
                seat = "001",
                startMinute = 14 * 60,
                endMinute = 18 * 60,
                status = SegmentStatus.FAILED,
                failureReason = "座位已被占用",
            ),
            status = SeatLedgerRunStatus.PARTIAL,
        )
        val encoded = SeatLedgerCodec.encode(original)
        val decoded = SeatLedgerCodec.decode(encoded)
        assertEquals(SeatLedgerLoad.Loaded(original), decoded)
    }

    @Test
    fun `不支持的schema版本与越界字段都判为损坏`() {
        val encoded = SeatLedgerCodec.encode(record())
        val wrongVersion = encoded.replace("\"schemaVersion\":1", "\"schemaVersion\":999")
        assertTrue(SeatLedgerCodec.decode(wrongVersion) is SeatLedgerLoad.Corrupt)

        val badSeat = encoded.replace("\"seat\":\"001\"", "\"seat\":\"1\"")
        assertTrue(SeatLedgerCodec.decode(badSeat) is SeatLedgerLoad.Corrupt)

        val badStatus = encoded.replace("\"status\":\"SUCCESS\"", "\"status\":\"WHATEVER\"")
        assertTrue(SeatLedgerCodec.decode(badStatus) is SeatLedgerLoad.Corrupt)
    }

    @Test
    fun `账本只写结构化字段不含任何凭据或Cookie信息`() {
        val encoded = SeatLedgerCodec.encode(record()).lowercase()
        val forbidden = listOf("cookie", "password", "passwd", "pwd", "studentid", "学号", "口令", "token", "jsessionid")
        for (word in forbidden) {
            assertFalse(encoded.contains(word.lowercase()), "账本不应包含 $word")
        }
    }

    @Test
    fun `存储按目标日读写并区分缺失`() {
        val port = object : SeatLedgerPort {
            val map = mutableMapOf<LocalDate, String>()
            override fun readRaw(date: LocalDate): String? = map[date]
            override fun writeRaw(date: LocalDate, raw: String) {
                map[date] = raw
            }
        }
        val store = SeatLedgerStore(port)
        assertEquals(SeatLedgerLoad.Missing, store.load(date))
        store.save(record())
        assertEquals(SeatLedgerLoad.Loaded(record()), store.load(date))
        assertEquals(SeatLedgerLoad.Missing, store.load(date.plusDays(1)))
    }
}
