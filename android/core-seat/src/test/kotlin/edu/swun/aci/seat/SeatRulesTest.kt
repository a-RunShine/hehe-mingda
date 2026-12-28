package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatRulesTest {

    @Test
    fun `规则常量与规格一致`() {
        assertEquals(18, SeatRules.OPEN_TIME.hour)
        assertEquals(0, SeatRules.OPEN_TIME.minute)
        assertEquals(4, SeatRules.MAX_SIMULTANEOUS_RESERVATIONS)
        assertEquals(360, SeatRules.MAX_RESERVATION_MINUTES)
        assertEquals(30, SeatRules.SLOT_MINUTES)
        assertEquals(20, SeatRules.FLEX_WINDOW_MINUTES)
        assertEquals(12611, SeatRules.FIRST_ROOM_ID)
        assertEquals("南馆 2F-B", SeatRules.FIRST_ROOM_NAME)
        assertEquals(48, SeatRules.SLOT_COUNT)
    }

    @Test
    fun `18点前开放当天预约目标为次日_18点后下一次开放对应后天`() {
        val before = LocalDateTime.of(2026, 12, 28, 17, 59)
        assertEquals(LocalDateTime.of(2026, 12, 28, 18, 0), SeatRules.nextOpeningAt(before))
        assertEquals(LocalDate.of(2026, 12, 29), SeatRules.nextOpeningTargetDate(before))
        assertFalse(SeatRules.isOpeningTimeReached(before))

        val atOpening = LocalDateTime.of(2026, 12, 28, 18, 0)
        assertEquals(LocalDateTime.of(2026, 12, 28, 18, 0), SeatRules.nextOpeningAt(atOpening))
        assertEquals(LocalDate.of(2026, 12, 29), SeatRules.nextOpeningTargetDate(atOpening))
        assertTrue(SeatRules.isOpeningTimeReached(atOpening))

        val after = LocalDateTime.of(2026, 12, 28, 19, 0)
        assertEquals(LocalDateTime.of(2026, 12, 29, 18, 0), SeatRules.nextOpeningAt(after))
        assertEquals(LocalDate.of(2026, 12, 30), SeatRules.nextOpeningTargetDate(after))
    }

    @Test
    fun `执行日次日为预约目标日`() {
        assertEquals(
            LocalDate.of(2026, 12, 29),
            SeatRules.targetDateForRun(LocalDate.of(2026, 12, 28)),
        )
        assertEquals(
            LocalDate.of(2026, 12, 29),
            SeatRules.bookingDateForOpening(LocalDate.of(2026, 12, 28)),
        )
    }

    @Test
    fun `下次开放提示用平实中文说明日期`() {
        val before = LocalDateTime.of(2026, 12, 28, 9, 0)
        assertEquals("今天 18:00 开放明天（12-29）的预约", SeatRules.nextOpeningHint(before))

        val after = LocalDateTime.of(2026, 12, 28, 20, 0)
        assertEquals("明天 18:00 开放 12-30 的预约", SeatRules.nextOpeningHint(after))
    }

    @Test
    fun `30分钟对齐与格式化`() {
        assertTrue(SeatRules.isSlotAligned(0))
        assertTrue(SeatRules.isSlotAligned(570))
        assertFalse(SeatRules.isSlotAligned(15))
        assertEquals("08:00", SeatRules.formatMinute(480))
        assertEquals("00:30", SeatRules.formatMinute(30))
        assertEquals("24:00", SeatRules.formatMinute(1440))
        assertEquals(480, SeatRules.parseMinute("08:00"))
        assertEquals(1440, SeatRules.parseMinute("24:00"))
        assertNull(SeatRules.parseMinute("8:0"))
        assertNull(SeatRules.parseMinute("25:00"))
    }
}

class SeatNumbersTest {

    @Test
    fun `座位号保留前导零并校验范围`() {
        assertTrue(SeatNumbers.isValid("001"))
        assertTrue(SeatNumbers.isValid("540"))
        assertFalse(SeatNumbers.isValid("1"))
        assertFalse(SeatNumbers.isValid("000"))
        assertFalse(SeatNumbers.isValid("541"))
        assertFalse(SeatNumbers.isValid("abc"))
        assertEquals("001", SeatNumbers.normalizeOrNull("1"))
        assertEquals("010", SeatNumbers.normalizeOrNull(" 10 "))
        assertEquals("540", SeatNumbers.normalizeOrNull("540"))
        assertNull(SeatNumbers.normalizeOrNull("541"))
        assertNull(SeatNumbers.normalizeOrNull("0"))
        assertNull(SeatNumbers.normalizeOrNull(""))
        assertEquals(540, SeatNumbers.all().size)
        assertEquals("001", SeatNumbers.all().first())
        assertEquals("540", SeatNumbers.all().last())
        assertEquals("007", SeatNumbers.display("007"))
    }
}
