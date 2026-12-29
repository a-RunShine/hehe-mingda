package edu.swun.aci.app.seat

import edu.swun.aci.app.ui.seat.OfficialSeatTarget
import edu.swun.aci.app.ui.seat.describeBookingOutcome
import edu.swun.aci.app.ui.seat.isOfficialSchoolPage
import edu.swun.aci.seat.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SeatBookingPresentationTest {
    private val date = LocalDate.of(2027, 1, 7)
    private val key = SeatKey(SeatAreas.ALL.last().roomId, "399")
    private fun outcome(a: SegmentStatus, b: SegmentStatus): BookingRunOutcome.Planned {
        return BookingRunOutcome.Planned(date, DayPlan(date, key.area.room, key.seatNum, StudyPeriod(600, 840),
            listOf(ReservationSegment(date, key.area.room, key.seatNum, 600, 720, status = a, failureReason = if (a == SegmentStatus.FAILED) "学校反馈A" else null),
                ReservationSegment(date, key.area.room, key.seatNum, 720, 840, status = b, failureReason = if (b == SegmentStatus.FAILED) "学校反馈B" else null)), emptyList()))
    }
    @Test fun knownFailurePreservesAllSegmentReasons() {
        val text = describeBookingOutcome(outcome(SegmentStatus.FAILED, SegmentStatus.FAILED))
        assertTrue(text.contains("10:00–12:00：学校反馈A"))
        assertTrue(text.contains("12:00–14:00：学校反馈B"))
    }
    @Test fun partialAndUnknownRemainDistinct() {
        val partial = describeBookingOutcome(outcome(SegmentStatus.RESERVED, SegmentStatus.FAILED))
        assertTrue(partial.contains("部分成功"))
        assertTrue(partial.contains("学校反馈B"))
        val unknown = describeBookingOutcome(outcome(SegmentStatus.SUBMITTING, SegmentStatus.RESERVED_UNVERIFIED))
        assertTrue(unknown.contains("待核验"))
        assertTrue(unknown.contains("不要重复提交"))
        assertFalse(unknown.contains("预约失败"))
        assertTrue(describeBookingOutcome(outcome(SegmentStatus.RESERVED, SegmentStatus.RESERVED)).startsWith("预约成功"))
    }
    @Test fun officialFallbackUsesSameRoomAndDayAndBlocksUntrustedTopLevelUrls() {
        val target = OfficialSeatTarget(key, date)
        assertTrue(target.url.contains("id=${key.roomId}&day=$date"))
        assertTrue(isOfficialSchoolPage(target.url))
        assertTrue(isOfficialSchoolPage("https://authserver.swun.edu.cn/login"))
        assertFalse(isOfficialSchoolPage("http://office.chaoxing.com"))
        assertFalse(isOfficialSchoolPage("https://chaoxing.com.untrusted.invalid"))
        assertFalse(isOfficialSchoolPage("https://untrusted.invalid/?redirect=office.chaoxing.com"))
        assertFalse(isOfficialSchoolPage("https://office.chaoxing.com@untrusted.invalid"))
    }
}
