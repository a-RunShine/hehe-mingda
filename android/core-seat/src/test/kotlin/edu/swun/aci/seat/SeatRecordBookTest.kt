package edu.swun.aci.seat

import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SeatRecordBookTest {
    private val day = LocalDate.of(2026, 12, 30)
    private val room = SeatRooms.NAN_GUAN_2F_B
    private fun row(id: String?, status: Int = 0, date: LocalDate? = day, seat: String = "012") =
        SeatReservationRecord(id, seat, 600, 720, date, status, room.id)
    private fun local(id: String?, status: SegmentStatus = SegmentStatus.RESERVED) = SeatTodayResult.Present(
        SeatLedgerRecord(day, room, "012", StudyPeriod(600, 720),
            segments = listOf(ReservationSegment(day, room, "012", 600, 720, id, status)), updatedAt = day.atStartOfDay()))

    @Test fun agendaShowsAllUpcomingSlotsAndGapsWithoutGuessingAttendance() {
        val morning = row("A").copy(startMinute = 630, endMinute = 840)
        val booked = listOf(morning, row("B").copy(startMinute=960,endMinute=1020), row("C").copy(startMinute=1080,endMinute=1140))
        val book = SeatRecordBook.of(SeatReservationsResult.Success(day, booked), emptyMap())
        assertEquals(3, book.activeSegments(day, 590).size)
        assertEquals(listOf(960,1080), book.activeSegments(day,840).map { it.startMinute })
        assertEquals(listOf(MinuteRange(600,630), MinuteRange(840,960), MinuteRange(1020,1080), MinuteRange(1140,1350)),
            book.freeWindows(day, 596, 1356))
        assertEquals(1, book.remainingQuota(day))
        val incomplete = SeatRecordBook.of(SeatReservationsResult.Success(day,listOf(morning.copy(startMinute=null))),emptyMap())
        assertNull(incomplete.remainingQuota(day))
        assertNull(incomplete.freeWindows(day, 596, 1356))
        val offline = SeatRecordBook.of(SeatReservationsResult.TransportFailed("offline"),mapOf(day to local("device")))
        assertFalse(offline.activeSegments(day, 500).single().official)
        assertNull(offline.freeWindows(day, 500, 1350))
    }

    @Test fun deskReadsOnlyAuthenticatedOfficialListOnceAndDoesNotWriteLocalState() = runTest {
        var connected = false
        var gets = 0
        val session = object : ChaoxingSessionPort {
            override fun hasCookie() = connected
            override fun clear() = error("unexpected logout")
        }
        val saved = object : SeatLedgerPort {
            override fun readRaw(date: LocalDate): String? = null
            override fun writeRaw(date: LocalDate, raw: String) = error("unexpected ledger write")
        }
        val prefs = object : SeatPreferencesPort {
            override fun readRaw(): String? = null
            override fun writeRaw(raw: String) = error("unexpected preference write")
            override fun clear() = error("unexpected preference change")
        }
        val adapter = ChaoxingSeatReadAdapter(cookieHeader = { if (connected) "UID=fixture" else null },
            httpGet = { url, _ ->
                assertEquals(ChaoxingSeatEndpoints.reserveListUrl(), url)
                gets++
                SeatHttpResponse(200, """{"success":true,"data":{"reserveList":[
                    {"id":"app-booked","seatNum":"35","day":"2026-12-29","startTime":"10:00","endTime":"12:00","status":7}
                ]}}""")
            })
        val desk: SeatDesk = DefaultSeatDesk(prefs, adapter, session, saved)
        assertInstanceOf(SeatReservationsResult.SessionExpired::class.java, desk.loadReservationBook(day).school)
        assertEquals(0, gets)
        connected = true
        val open = desk.loadReservationBook(day)
        assertEquals(1, gets)
        assertEquals("035", open.officialOn(day.minusDays(1)).single().seat)
        assertTrue(open.official.single().isCancelledStatus)
        connected = false
        val signedOut = desk.loadReservationBook(day)
        assertTrue(signedOut.official.isEmpty())
        assertInstanceOf(SeatReservationsResult.SessionExpired::class.java, signedOut.school)
        assertEquals(1, gets)
    }

    @Test fun partialServerPageEvenWhenShort() {
        val body = """{"success":true,"data":{"reserveList":[],"hasMore":true,"totalCount":4}}"""
        val parsed = SeatJsonParser.parseReservations(body, day) as SeatJsonParser.ReservationsParse.Ok
        assertFalse(parsed.completePage, "server says more rows exist; do not claim no reservations")
    }

    @Test fun showsOldAndFutureOfficialBookingsWithoutAnyLocalBooking() {
        val old = row("old", 2, day.minusDays(4))
        val upcoming = row("future", 0, day.plusDays(2))
        val undated = row("missing-date", 7, null)
        val book = SeatRecordBook.of(SeatReservationsResult.Success(day, listOf(old, upcoming, undated)), emptyMap())
        assertEquals(listOf(day.plusDays(2), day.minusDays(4)), book.dates)
        assertEquals(listOf(old), book.officialOn(day.minusDays(4)))
        assertEquals(listOf(undated), book.officialOn(null))
        assertTrue(book.officialOn(day).isEmpty())
    }
    @Test fun authoritativeCancellationOverridesMatchingLocalSuccessButNeverAnUnrelatedReceipt() {
        val old = row("A", 7)
        val distinct = row("B", 0)
        val remote = SeatReservationsResult.Success(day, listOf(old, old, distinct))
        val book = SeatRecordBook.of(remote, mapOf(day to local("A")))
        assertEquals(listOf(old, distinct), book.officialOn(day))
        assertEquals(SeatTodayResult.Missing, book.localOn(day))
        assertEquals(local("C"), SeatRecordBook.of(remote, mapOf(day to local("C"))).localOn(day))
        assertEquals(local(null), SeatRecordBook.of(remote, mapOf(day to local(null))).localOn(day))
    }
    @Test fun uniqueExactLocationAndTimeCanMergeOnlyConsistentEvidence() {
        val official = row("X", 0)
        fun merge(r: SeatReservationRecord, deviceId: String?) = SeatRecordBook.of(
            SeatReservationsResult.Success(day, listOf(r)), mapOf(day to local(deviceId)))
        assertEquals(SeatTodayResult.Missing, merge(official, null).localOn(day))
        assertEquals(SeatTodayResult.Missing, merge(official.copy(reserveId = null), "X").localOn(day))
        assertEquals(local(null), merge(official.copy(status = 7), null).localOn(day))
        assertEquals(local(null), merge(official.copy(roomId = room.id + 1), null).localOn(day))
        assertEquals(local(null), merge(official.copy(startMinute = 610), null).localOn(day))
    }
    @Test fun failuresPreserveLocalReceiptsAndNeverBecomeConfirmedEmptyOrCancelled() {
        val offline = SeatReservationsResult.TransportFailed("offline")
        val book = SeatRecordBook.of(offline, mapOf(day to local("local")))
        assertEquals(offline, book.school)
        assertEquals(local("local"), book.localOn(day))
        val partial = SeatReservationsResult.Success(day, listOf(row("X")), completePage = false)
        assertEquals(partial, SeatRecordBook.of(partial, emptyMap()).school)
        val conflict = SeatRecordBook.of(partial.copy(reservations = listOf(row("X", 7), row("X", 1))), emptyMap())
        assertNull(conflict.official.single().status)
        assertFalse(conflict.official.single().isCheckedInStatus)
    }

    @Test fun preservesSchoolProvidedLabelsWithoutInterpretingUnknownAttendance() {
        val body = """{"success":true,"data":{"reserveList":[{"id":"id","roomName":"阅览室","status":"特殊处理中"}]}}"""
        val row = (SeatJsonParser.parseReservations(body, day) as SeatJsonParser.ReservationsParse.Ok).reservations.single()
        assertEquals("阅览室", row.roomName)
        assertEquals("特殊处理中", row.statusName)
        assertNull(row.status)
        assertNull(row.date)
        assertFalse(row.isCheckedInStatus)
    }

    @Test fun reusedSchoolIdWithDifferentIntervalCannotEraseTheLocalReceiptOrGrantQuota() {
        val wrongSlot = row("same-id", 7).copy(startMinute = 720, endMinute = 840)
        val original = local("same-id")
        val book = SeatRecordBook.of(SeatReservationsResult.Success(day, listOf(wrongSlot)), mapOf(day to original))
        assertEquals(original, book.localOn(day))
        assertNull(book.remainingQuota(day))
    }
}
