package edu.swun.aci.app.ui.app

import edu.swun.aci.app.ui.seat.SeatRoutes
import edu.swun.aci.app.seat.AndroidSeatNotifier
import edu.swun.aci.app.seat.SeatNotificationMapping
import edu.swun.aci.seat.CheckInStatus
import edu.swun.aci.seat.ReservationSegment
import edu.swun.aci.seat.SeatAttendanceRecord
import edu.swun.aci.seat.SeatLedgerLoad
import edu.swun.aci.seat.SeatLedgerRecord
import edu.swun.aci.seat.SeatLedgerRunStatus
import edu.swun.aci.seat.SeatNotificationKind
import edu.swun.aci.seat.SeatRooms
import edu.swun.aci.seat.SegmentStatus
import edu.swun.aci.seat.StudyPeriod
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SeatHomeTicketTest {
    private val date = LocalDate.of(2030, 3, 5)
    private val room = SeatRooms.NORTH_2F_ARC
    private val before = date.atTime(7, 0)
    private fun segment(start: Int, end: Int, status: SegmentStatus = SegmentStatus.RESERVED) =
        ReservationSegment(date, room, "007", start, end, status = status)
    private fun ledger(vararg segments: ReservationSegment) = SeatLedgerRecord(
        date = date, room = room, seat = "007", studyPeriod = StudyPeriod(600, 960),
        segments = segments.toList(), updatedAt = before,
    )
    private fun project(r: SeatLedgerRecord, hour: Int = 7) =
        projectSeatHomeSummary(date, SeatLedgerLoad.Loaded(r), date.atTime(hour, 0))

    @Test fun missingAndOnlyPlannedDoNotCreateTickets() {
        assertNull(projectSeatHomeSummary(date, SeatLedgerLoad.Missing, before))
        assertNull(project(ledger(segment(600, 660, SegmentStatus.PLANNED))))
        assertTrue(projectSeatHomeSummary(date, SeatLedgerLoad.Corrupt("test"), before)!!.items.isEmpty())
    }

    @Test fun contiguousPartsOfTheSameOfficialOrderHaveOneTicketAndStillNeedAttendance() {
        val record = ledger(segment(600, 660).copy(reserveId = "fixture-A"), segment(660, 720).copy(reserveId = "fixture-A"))
        val ticket = project(record)!!.items.single()
        assertEquals("007", ticket.seat)
        assertEquals(room.name, ticket.areaName)
        assertEquals("10:00–12:00", ticket.timeRange)
        assertNotEquals(SeatHomeTone.DONE, ticket.tone)
        assertNotEquals("已签到", ticket.attendance)
        assertTrue(ticket.instruction.contains("签到"))
        assertTrue(projectSeatHomeSummary(date, SeatLedgerLoad.Loaded(record), before.minusDays(1))!!.dateText.startsWith("明天"))
    }

    @Test fun consecutiveDistinctOrMissingOrderIdsNeverShareAttendance() {
        for ((idA, idB) in listOf("fixture-A" to "fixture-B", null to null)) {
            val record = ledger(segment(600, 660).copy(reserveId = idA), segment(660, 720).copy(reserveId = idB))
                .copy(attendance = listOf(SeatAttendanceRecord(date, "007", 600, 660,
                    checkInStatus = CheckInStatus.CHECKED_IN, roomId = room.id)))
            val tickets = project(record)!!.items
            assertEquals(listOf("10:00–11:00", "11:00–12:00"), tickets.map { it.timeRange })
            assertEquals("已签到", tickets.first().attendance)
            assertNotEquals(SeatHomeTone.DONE, tickets.last().tone)
        }
    }

    @Test fun verifiedAndUnverifiedAttendanceNeverLookAlike() {
        val r = ledger(segment(600, 660))
        fun withStatus(status: CheckInStatus) = r.copy(attendance = listOf(
            SeatAttendanceRecord(date, "007", 600, 660, checkInStatus = status, roomId = room.id),
        ))
        assertEquals("已签到", project(withStatus(CheckInStatus.CHECKED_IN))!!.items.single().attendance)
        val ambiguous = project(withStatus(CheckInStatus.CHECKED_IN_UNVERIFIED))!!.items.single()
        assertNotEquals(SeatHomeTone.DONE, ambiguous.tone)
        assertNotEquals("已签到", ambiguous.attendance)
        assertNotEquals(SeatHomeTone.DONE, project(withStatus(CheckInStatus.STATUS_UNKNOWN))!!.items.single().tone)
        assertNotEquals(SeatHomeTone.DONE, project(withStatus(CheckInStatus.OFFICIAL_ACTION_REQUIRED))!!.items.single().tone)
    }

    @Test fun pendingAndFailedRangesAreNeverIncludedInConfirmedTicket() {
        val r = ledger(segment(600, 660), segment(660, 720, SegmentStatus.RESERVED_UNVERIFIED),
            segment(720, 780, SegmentStatus.FAILED)).copy(status = SeatLedgerRunStatus.PARTIAL)
        val result = project(r)!!
        assertEquals("10:00–11:00", result.items.single().timeRange)
        val issue = requireNotNull(result.issue)
        assertTrue(issue.contains("11:00–12:00 预约结果待核对"))
        assertTrue(issue.contains("12:00–13:00 未订到"))
        val unknownOnly = project(ledger(segment(600, 660, SegmentStatus.SUBMITTING)))!!
        assertTrue(unknownOnly.items.isEmpty())
        assertTrue(unknownOnly.issue!!.contains("请先别重复提交"))
    }

    @Test fun cancellationRefusedByTheSchoolDoesNotRemoveTheReservationOrClaimAttendance() {
        val r = ledger(segment(600, 660)).copy(
            message = "取消失败：取消次数已达上限",
            attendance = listOf(SeatAttendanceRecord(date, "007", 600, 660,
                checkInStatus = CheckInStatus.OFFICIAL_ACTION_REQUIRED, roomId = room.id)),
        )
        val summary = project(r, hour = 10)!!
        val ticket = summary.items.single()
        assertEquals("10:00–11:00", ticket.timeRange)
        assertNotEquals(SeatHomeTone.DONE, ticket.tone)
        assertNotEquals("已签到", ticket.attendance)
        assertTrue(ticket.instruction.contains("待履约"))
        assertFalse(summary.issue.orEmpty().contains("已取消"))
    }

    @Test fun schoolCancelledOnlyRemovesThatSegmentNotItsNeighbour() {
        val r = ledger(segment(600, 660, SegmentStatus.CANCELLED), segment(660, 720))
        val result = project(r)!!
        assertEquals("11:00–12:00", result.items.single().timeRange)
        assertEquals("10:00–11:00 校方已取消", result.issue)
        val onlyCancelled = project(ledger(segment(600, 660, SegmentStatus.CANCELLED)))!!
        assertTrue(onlyCancelled.items.isEmpty())
        assertEquals("10:00–11:00 校方已取消", onlyCancelled.issue)
    }

    @Test fun sameNumberInTwoRoomsDoesNotShareCheckedInEvidence() {
        val a = segment(600, 660)
        val b = a.copy(room = SeatRooms.CORRIDOR_2F)
        val record = ledger(a, b).copy(attendance = listOf(
            SeatAttendanceRecord(date, "007", 600, 660, checkInStatus = CheckInStatus.CHECKED_IN, roomId = b.room.id),
        ))
        val items = project(record)!!.items
        assertEquals(SeatHomeTone.DONE, items.single { it.areaName == b.room.name }.tone)
        assertNotEquals(SeatHomeTone.DONE, items.single { it.areaName == a.room.name }.tone)
    }

    @Test fun notificationResultsOpenReceiptsNotAnUnrelatedSettingsOrSubmissionFlow() {
        listOf(SeatNotificationKind.SUCCESS, SeatNotificationKind.PARTIAL, SeatNotificationKind.PENDING_VERIFY,
            SeatNotificationKind.ATTENDANCE_SUCCESS, SeatNotificationKind.ATTENDANCE_MISSED).forEach {
            assertEquals(AndroidSeatNotifier.SEAT_RECEIPTS_SECTION, SeatNotificationMapping.sectionFor(it))
            assertEquals("查看我的预约", SeatNotificationMapping.actionFor(it))
            assertEquals(MeSub.SEAT_RECEIPTS, SeatRoutes.fromNotification(SeatNotificationMapping.sectionFor(it)))
        }
        assertNull(SeatRoutes.fromNotification("permissions"))
        assertEquals(AndroidSeatNotifier.SEAT_DEEP_LINK_SECTION,
            SeatNotificationMapping.sectionFor(SeatNotificationKind.PREFERENCES_CORRUPT))
    }
}
