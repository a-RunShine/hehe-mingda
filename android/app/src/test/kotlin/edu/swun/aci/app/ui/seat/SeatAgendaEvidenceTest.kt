package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SeatAgendaEvidenceTest {
    private val date = LocalDate.of(2027, 2, 3)
    private val area = SeatAreas.ALL.first()
    private fun row(id: String, seat: String, status: Int = SeatReservationRecord.STATUS_PENDING, day: LocalDate = date) =
        SeatReservationRecord(id, seat, 630, 750, day, status, area.roomId, area.shortName)
    private fun book(vararg rows: SeatReservationRecord, complete: Boolean = true, day: LocalDate = date) =
        SeatRecordBook.of(SeatReservationsResult.Success(day, rows.toList(), complete), emptyMap())
    private fun project(result: SeatAgendaCompletion?, cache: SeatAgendaCache = SeatAgendaCache(),
        local: SeatTodayResult? = SeatTodayResult.Missing, localFailed: Boolean = false,
        refreshing: Boolean = false, setup: Boolean = false, day: LocalDate = date) =
        seatAgendaEvidence(day, 600, result, cache, local, localFailed, setup, refreshing)

    private fun blocked(evidence: SeatAgendaEvidence, phase: SeatAgendaPhase) {
        assertEquals(phase, evidence.phase)
        assertFalse(evidence.ready)
        assertNull(evidence.quota)
        assertNull(evidence.windows)
    }

    @Test fun pendingIsNotEmptyAndCompleteEmptyCanAuthorizeOnlyFreshDate() {
        blocked(project(null), SeatAgendaPhase.CHECKING)
        blocked(project(SeatAgendaCompletion(book()), local = null), SeatAgendaPhase.CHECKING)
        blocked(project(SeatAgendaCompletion(book()), setup = true), SeatAgendaPhase.CHECKING)
        val verified = project(SeatAgendaCompletion(book()))
        assertTrue(verified.ready)
        assertTrue(verified.rows.isEmpty())
        assertEquals(4, verified.quota)
        assertTrue(verified.windows.orEmpty().isNotEmpty())
        // A list carrying a future row still cannot re-label yesterday's date-bound response.
        val late = book(row("future", "011", day = date.plusDays(1)))
        val denied = project(SeatAgendaCompletion(late), day = date.plusDays(1))
        blocked(denied, SeatAgendaPhase.UNAVAILABLE)
        assertTrue(denied.rows.isEmpty())
        assertEquals(SeatAgendaCache(), SeatAgendaCache().observe(date.plusDays(1), late))
    }

    @Test fun freshExistingReceiptAndLocalPendingAreNotReplacedByFinder() {
        val result = SeatAgendaCompletion(book(row("fixture", "012")))
        val pendingLocal = project(result, local = null)
        blocked(pendingLocal, SeatAgendaPhase.CHECKING)
        assertEquals("012", pendingLocal.rows.single().seat)
        assertTrue(pendingLocal.rows.single().official)
        val ready = project(result)
        assertTrue(ready.ready)
        assertEquals(3, ready.quota)
        assertEquals("012", ready.rows.single().seat)
        assertTrue(ready.rows.single().official)
    }

    @Test fun pendingAndFailedRefreshRetainPreviousRowsButNoFreshAuthority() {
        val known = book(row("first", "013"))
        val cached = SeatAgendaCache().observe(date, known)
        val pending = project(null, cache = cached)
        blocked(pending, SeatAgendaPhase.CHECKING)
        assertEquals("013", pending.rows.single().seat)
        assertFalse(pending.rows.single().official)
        assertEquals("上次记录 · 待核对", pending.rows.single().statusLabel)
        val inFlight = project(SeatAgendaCompletion(known), cached, refreshing = true)
        blocked(inFlight, SeatAgendaPhase.CHECKING)
        assertFalse(inFlight.rows.single().official)
        val failed = project(SeatAgendaCompletion(null), cached)
        blocked(failed, SeatAgendaPhase.UNAVAILABLE)
        assertEquals(pending.rows, failed.rows)
        val recoveredEmpty = project(SeatAgendaCompletion(book()), cached)
        assertTrue(recoveredEmpty.ready)
        assertTrue(recoveredEmpty.rows.isEmpty())
    }

    @Test fun incompleteCancellationDoesNotResurrectFromAnOlderCompletePage() {
        val old = row("old", "014")
        val initial = SeatAgendaCache().observe(date, book(old))
        val partialCancelled = book(old.copy(status = SeatReservationRecord.STATUS_CANCELLED), complete = false)
        val newer = initial.observe(date, partialCancelled)
        val partial = project(SeatAgendaCompletion(partialCancelled), newer)
        blocked(partial, SeatAgendaPhase.INCOMPLETE)
        assertTrue(partial.rows.isEmpty())
        val failureAfterKnownCancellation = project(SeatAgendaCompletion(null), newer)
        blocked(failureAfterKnownCancellation, SeatAgendaPhase.UNAVAILABLE)
        assertTrue(failureAfterKnownCancellation.rows.isEmpty())
        val partialMissing = book(complete = false)
        val missing = project(SeatAgendaCompletion(partialMissing), initial.observe(date, partialMissing))
        blocked(missing, SeatAgendaPhase.INCOMPLETE)
        assertEquals("014", missing.rows.single().seat)
        assertFalse(missing.rows.single().official)
    }

    @Test fun sessionExpiryDropsPriorOfficialRowsAndLocalFailureCannotGrantActions() {
        val initial = SeatAgendaCache().observe(date, book(row("prior", "015")))
        val expired = SeatRecordBook.of(SeatReservationsResult.SessionExpired("fixture"), emptyMap())
        assertEquals(SeatAgendaCache(), initial.observe(date, expired))
        val signedOut = project(SeatAgendaCompletion(expired), initial)
        blocked(signedOut, SeatAgendaPhase.CONNECT)
        assertTrue(signedOut.rows.isEmpty())
        blocked(project(SeatAgendaCompletion(book()), localFailed = true), SeatAgendaPhase.UNAVAILABLE)
        blocked(project(SeatAgendaCompletion(book()), local = SeatTodayResult.Corrupt("fixture")), SeatAgendaPhase.INCOMPLETE)
    }

    @Test fun knownCachedCancellationDoesNotReviveMatchingLocalReceiptDuringUnknown() {
        val cancelled = row("same-id", "023", status = SeatReservationRecord.STATUS_CANCELLED)
        val known = SeatAgendaCache().observe(date, book(cancelled))
        fun local(id: String) = SeatTodayResult.Present(SeatLedgerRecord(date, area.room, "023", StudyPeriod(630, 750),
            segments = listOf(ReservationSegment(date, area.room, "023", 630, 750,
                status = SegmentStatus.RESERVED, reserveId = id)), status = SeatLedgerRunStatus.SUCCESS,
            updatedAt = date.atTime(9, 0)))
        val pending = project(null, known, local = local("same-id"))
        blocked(pending, SeatAgendaPhase.CHECKING)
        assertTrue("known canceled receipt must not become a provisional active row again", pending.rows.isEmpty())
        val offline = project(SeatAgendaCompletion(null), known, local = local("same-id"))
        blocked(offline, SeatAgendaPhase.UNAVAILABLE)
        assertTrue(offline.rows.isEmpty())
        val distinct = project(null, known, local = local("new-id"))
        assertEquals("023", distinct.rows.single().seat)
        assertFalse(distinct.rows.single().official)
    }

    @Test fun historyExitOnlyRequestsFreshTargetReadWhenEvidenceChangedOrIncomplete() {
        val active = row("id", "024")
        val displayed = book(active)
        val same = book(active)
        val cancelled = book(active.copy(status = SeatReservationRecord.STATUS_CANCELLED))
        assertFalse(agendaNeedsReconciliation(date, displayed, same))
        assertTrue(agendaNeedsReconciliation(date, displayed, cancelled))
        assertTrue(agendaNeedsReconciliation(date, displayed, book(active, complete = false)))
        val wrongDay = SeatRecordBook.of(SeatReservationsResult.Success(date.plusDays(1), listOf(active)), emptyMap())
        assertTrue(agendaNeedsReconciliation(date, displayed, wrongDay))
        assertTrue(agendaNeedsReconciliation(date, displayed, null))
        assertTrue(agendaNeedsReconciliation(date, null, same))
        assertTrue(agendaNeedsReconciliation(date.plusDays(1), displayed, same))
    }
}
