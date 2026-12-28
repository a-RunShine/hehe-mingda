package edu.swun.aci.seat

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChaoxingCookiesTest {

    @Test
    fun `超星白名单独立且不含任何校园会话票据`() {
        val forbidden = setOf("CASTGC", "happyVoyage", "Authorization", "EM_TOKEN", "JSESSIONID_CAMPUS")
        assertTrue(ChaoxingCookies.AUTH_COOKIE_NAMES.isNotEmpty())
        for (name in forbidden) {
            assertFalse(ChaoxingCookies.isAuthCookie(name), "超星白名单混入了 $name")
        }
        assertTrue(ChaoxingCookies.isAuthCookie("cx_p_token"))
        assertTrue(ChaoxingCookies.isAuthCookie("JSESSIONID"))
    }

    @Test
    fun `只对白名单名字生成过期头且只落在超星host`() {
        val expiries = ChaoxingCookies.expiries(setOf("cx_p_token", "CASTGC", "happyVoyage", "UID"))
        assertTrue(expiries.isNotEmpty())
        assertEquals(setOf("cx_p_token", "UID"), expiries.map { it.name }.toSet())
        for (expiry in expiries) {
            assertTrue(expiry.url.startsWith("https://office.chaoxing.com") || expiry.url.startsWith("https://passport2.chaoxing.com"))
            assertTrue(ChaoxingCookies.isAllowedHost(java.net.URI(expiry.url).host))
            assertFalse(expiry.url.contains("swun.edu.cn"))
        }
    }

    @Test
    fun `过期头保留名字清空值并立即过期`() {
        val expiry = ChaoxingCookies.expiries(setOf("UID")).first()
        val header = expiry.headerValue()
        assertTrue(header.startsWith("UID=; Max-Age=0; path="))
        assertTrue(header.contains("Secure"))
        assertFalse(header.contains("swun"))
    }

    @Test
    fun `从Cookie头提取名字不保留值`() {
        val names = ChaoxingCookies.observedNames("UID=secret-value; cx_p_token=abc; malformed; JSESSIONID=xyz")
        assertEquals(setOf("UID", "cx_p_token", "JSESSIONID"), names)
        assertTrue(ChaoxingCookies.observedNames(null).isEmpty())
        assertTrue(ChaoxingCookies.observedNames("").isEmpty())
    }

    @Test
    fun `非超星host不允许清理`() {
        assertFalse(ChaoxingCookies.isAllowedHost("jwxt.swun.edu.cn"))
        assertFalse(ChaoxingCookies.isAllowedHost("authserver.swun.edu.cn"))
        assertFalse(ChaoxingCookies.isAllowedHost(null))
        assertTrue(ChaoxingCookies.isAllowedHost("office.chaoxing.com"))
        assertTrue(ChaoxingCookies.isAllowedHost("PASSPORT2.chaoxing.com"))
    }

    @Test
    fun `超星Cookie枚举地址使用真实getusedtimes路径`() {
        val urls = ChaoxingCookies.ENUMERATION_URLS
        assertTrue(urls.any { it == "https://office.chaoxing.com/data/apps/seat/getusedtimes" })
        assertTrue(urls.none { it.contains("/data/apps/seat/seat/") })
        assertTrue(urls.none { it.contains("room/info") || it.contains("seatgrid") })
    }
}

class SeatModelsTest {

    @Test
    fun `学习时段校验与格式化`() {
        val period = StudyPeriod(8 * 60, 18 * 60)
        assertEquals(600, period.durationMinutes)
        assertEquals("08:00", period.startText)
        assertEquals("18:00", period.endText)
        assertEquals(16, period.startSlot)
        assertEquals(36, period.endSlotExclusive)
        assertTrue(period.containsSlot(16))
        assertFalse(period.containsSlot(36))

        assertEquals(period, StudyPeriod.parseOrNull("08:00", "18:00"))
        assertEquals(null, StudyPeriod.parseOrNull("08:15", "18:00"))
        assertEquals(null, StudyPeriod.parseOrNull("18:00", "08:00"))
        assertEquals(null, StudyPeriod.parseOrNull("00:00", "24:30"))
    }

    @Test
    fun `偏好校验逐项给出明确原因`() {
        val valid = SeatPreferences(
            enabled = true,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = listOf("001", "002"),
            studyPeriod = StudyPeriod.DEFAULT,
        )
        assertTrue(SeatPreferencesValidator.validate(valid).isEmpty())

        val noCandidates = valid.copy(candidateSeats = emptyList())
        assertEquals(
            listOf(SeatPreferenceError.EMPTY_CANDIDATES),
            SeatPreferencesValidator.validate(noCandidates),
        )
        // 只保存时允许候选为空
        assertTrue(SeatPreferencesValidator.validate(noCandidates, requireCandidates = false).isEmpty())

        val bad = valid.copy(candidateSeats = listOf("001", "001", "999"))
        val errors = SeatPreferencesValidator.validate(bad)
        assertTrue(errors.contains(SeatPreferenceError.DUPLICATE_SEAT))
        assertTrue(errors.contains(SeatPreferenceError.INVALID_SEAT_NUMBER))

        assertTrue(
            SeatPreferencesValidator.validateStudyPeriod(8 * 60 + 10, 18 * 60)
                .contains(SeatPreferenceError.STUDY_PERIOD_NOT_ALIGNED),
        )
        assertTrue(
            SeatPreferencesValidator.validateStudyPeriod(18 * 60, 8 * 60)
                .contains(SeatPreferenceError.STUDY_PERIOD_TOO_SHORT),
        )
        assertTrue(
            SeatPreferencesValidator.validateStudyPeriod(-30, 18 * 60)
                .contains(SeatPreferenceError.STUDY_PERIOD_OUT_OF_RANGE),
        )
    }

    @Test
    fun `预约段时长与文本保留30分钟粒度`() {
        val segment = ReservationSegment(
            date = LocalDate.of(2026, 12, 29),
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "007",
            startMinute = 8 * 60,
            endMinute = 14 * 60,
        )
        assertEquals(360, segment.durationMinutes)
        assertEquals("6 小时", segment.durationHoursText)
        assertEquals("08:00–14:00", segment.timeRangeText)
        assertEquals(SegmentStatus.PLANNED, segment.status)
        assertEquals(
            "4 小时 30 分钟",
            segment.copy(endMinute = 12 * 60 + 30).durationHoursText,
        )
        assertEquals(
            "30 分钟",
            segment.copy(startMinute = 8 * 60, endMinute = 8 * 60 + 30).durationHoursText,
        )
    }

    @Test
    fun `签到签退窗口默认前后各20分钟并给出状态`() {
        val segment = ReservationSegment(
            date = LocalDate.of(2026, 12, 29),
            room = SeatRooms.NAN_GUAN_2F_B,
            seat = "001",
            startMinute = 8 * 60,
            endMinute = 10 * 60,
        )
        assertEquals(MinuteWindow(7 * 60 + 40, 8 * 60 + 20), AttendanceWindows.checkInWindow(segment))
        assertEquals(MinuteWindow(9 * 60 + 40, 10 * 60 + 20), AttendanceWindows.checkOutWindow(segment))

        assertEquals(CheckInStatus.NOT_YET_WINDOW, AttendanceWindows.checkInStatusAt(7 * 60 + 39, segment))
        assertEquals(CheckInStatus.WINDOW_OPEN, AttendanceWindows.checkInStatusAt(7 * 60 + 40, segment))
        assertEquals(CheckInStatus.WINDOW_OPEN, AttendanceWindows.checkInStatusAt(8 * 60 + 20, segment))
        assertEquals(CheckInStatus.MISSED, AttendanceWindows.checkInStatusAt(8 * 60 + 21, segment))
        assertEquals(CheckInStatus.CHECKED_IN, AttendanceWindows.checkInStatusAt(9 * 60, segment, alreadyCheckedIn = true))

        assertEquals(CheckOutStatus.NOT_DUE, AttendanceWindows.checkOutStatusAt(9 * 60 + 39, segment))
        assertEquals(CheckOutStatus.WINDOW_OPEN, AttendanceWindows.checkOutStatusAt(9 * 60 + 40, segment))
        assertEquals(CheckOutStatus.MISSED, AttendanceWindows.checkOutStatusAt(10 * 60 + 21, segment))
        assertEquals(CheckOutStatus.CHECKED_OUT, AttendanceWindows.checkOutStatusAt(11 * 60, segment, alreadyCheckedOut = true))
    }

    @Test
    fun `全部状态枚举都有中文标签`() {
        for (status in SegmentStatus.entries) assertTrue(status.label.isNotBlank())
        for (status in CheckInStatus.entries) assertTrue(status.label.isNotBlank())
        for (status in CheckOutStatus.entries) assertTrue(status.label.isNotBlank())
        for (reason in UncoveredReason.entries) assertTrue(reason.label.isNotBlank())
    }
}
