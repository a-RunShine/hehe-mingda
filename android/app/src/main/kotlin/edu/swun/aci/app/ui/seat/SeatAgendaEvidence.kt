package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.MinuteRange
import edu.swun.aci.seat.SeatAgendaSegment
import edu.swun.aci.seat.SeatRecordBook
import edu.swun.aci.seat.SeatReservationsResult
import edu.swun.aci.seat.SeatRules
import edu.swun.aci.seat.SeatTodayResult
import java.time.LocalDate

/** A completed read may be a transport failure; null completion means it has not returned yet. */
internal data class SeatAgendaCompletion(val book: SeatRecordBook?)

internal enum class SeatAgendaPhase { CHECKING, READY, CONNECT, UNAVAILABLE, INCOMPLETE }

/** Cache belongs to a single selected date and account-session generation. Never grants actions. */
internal data class SeatAgendaCache(
    val latest: SeatRecordBook? = null,
    val complete: SeatRecordBook? = null,
) {
    fun observe(date: LocalDate, book: SeatRecordBook?): SeatAgendaCache {
        val school = book?.school
        if (school is SeatReservationsResult.SessionExpired) return SeatAgendaCache()
        if (school !is SeatReservationsResult.Success || school.date != date) return this
        return SeatAgendaCache(book, if (school.completePage) book else complete)
    }
}

internal data class SeatAgendaEvidence(
    val phase: SeatAgendaPhase,
    val rows: List<SeatAgendaSegment>,
    val quota: Int?,
    val windows: List<MinuteRange>?,
) {
    val ready: Boolean get() = phase == SeatAgendaPhase.READY
}

private fun SeatAgendaSegment.sameSlot(other: SeatAgendaSegment) =
    roomId == other.roomId && seat == other.seat && startMinute == other.startMinute && endMinute == other.endMinute

private fun SeatRecordBook.hasOfficialSlot(date: LocalDate, segment: SeatAgendaSegment): Boolean =
    officialOn(date).any { it.roomId == segment.roomId && it.seat == segment.seat &&
        it.startMinute == segment.startMinute && it.endMinute == segment.endMinute }

private fun SeatAgendaSegment.stale(): SeatAgendaSegment =
    if (official) copy(official = false, statusLabel = "上次记录 · 待核对") else this

/** Project display evidence only. The quota, intervals and booking policy stay in core-seat. */
internal fun seatAgendaEvidence(
    date: LocalDate,
    nowMinute: Int,
    completion: SeatAgendaCompletion?,
    cache: SeatAgendaCache,
    local: SeatTodayResult?,
    localFailed: Boolean,
    setupPending: Boolean,
    schoolRefreshPending: Boolean,
): SeatAgendaEvidence {
    val candidate = completion?.book
    val response = candidate?.school as? SeatReservationsResult.Success
    // A response scoped to another date is not evidence for this date, even if it has rows.
    val current = candidate.takeUnless { response != null && response.date != date }
    val school = current?.school
    val complete = (school as? SeatReservationsResult.Success)?.completePage == true
    val quota = current?.remainingQuota(date)
    val schoolWaiting = schoolRefreshPending || completion == null
    val waiting = setupPending || schoolWaiting || (local == null && !localFailed)
    val phase = when {
        waiting -> SeatAgendaPhase.CHECKING
        school is SeatReservationsResult.SessionExpired -> SeatAgendaPhase.CONNECT
        localFailed || current == null || school !is SeatReservationsResult.Success -> SeatAgendaPhase.UNAVAILABLE
        !complete || quota == null || local is SeatTodayResult.Corrupt -> SeatAgendaPhase.INCOMPLETE
        else -> SeatAgendaPhase.READY
    }
    // Reuse the core receipt identity rules against already-observed official records.
    // An unknown response cannot resurrect a local receipt that its matching official
    // cancellation already disproved. A different new reservation ID stays separate.
    val displayBook = if (current != null && (complete || school is SeatReservationsResult.SessionExpired)) current else {
        var localEvidence = current?.localOn(date).let { if (it == null || it == SeatTodayResult.Missing) local ?: it else it }
        for (known in listOfNotNull(cache.complete, cache.latest)) {
            val record = localEvidence ?: break
            if (record == SeatTodayResult.Missing) break
            localEvidence = SeatRecordBook.of(known.school, mapOf(date to record)).localOn(date)
        }
        SeatRecordBook.of(school ?: SeatReservationsResult.TransportFailed("预约待核对"),
            localEvidence?.let { mapOf(date to it) }.orEmpty())
    }
    val latestRows = displayBook.activeSegments(date, nowMinute)
        .map { if (schoolWaiting) it.stale() else it }
    val priorRows = if (complete || school is SeatReservationsResult.SessionExpired) emptyList() else buildList<SeatAgendaSegment> {
        // If a newer partial page explicitly contains a formerly active, now cancelled row,
        // do not revive that row from a previous complete page.
        fun visit(book: SeatRecordBook?) {
            if (book == null) return
            for (row in book.activeSegments(date, nowMinute).filter { it.official }) {
                if (latestRows.any { it.sameSlot(row) } || any { it.sameSlot(row) } ||
                    current?.hasOfficialSlot(date, row) == true) continue
                add(row.stale())
            }
        }
        visit(cache.latest)
        val older = cache.complete
        if (older != null) {
            for (row in older.activeSegments(date, nowMinute).filter { it.official }) {
                if (cache.latest?.hasOfficialSlot(date, row) == true ||
                    latestRows.any { it.sameSlot(row) } || any { it.sameSlot(row) } ||
                    current?.hasOfficialSlot(date, row) == true) continue
                add(row.stale())
            }
        }
    }
    return SeatAgendaEvidence(phase, (latestRows + priorRows).sortedBy { it.startMinute },
        quota.takeIf { phase == SeatAgendaPhase.READY },
        if (phase == SeatAgendaPhase.READY) current?.freeWindows(date,
            maxOf(nowMinute, SeatRules.DEFAULT_OPEN_MINUTE), SeatRules.DEFAULT_CLOSE_MINUTE) else null)
}

/** History can report a changed account, but only a fresh target-date read may grant quota. */
internal fun agendaNeedsReconciliation(
    date: LocalDate,
    workspace: SeatRecordBook?,
    observed: SeatRecordBook?,
): Boolean {
    if (workspace == null || observed == null) return true
    val previous = workspace.school as? SeatReservationsResult.Success ?: return true
    val latest = observed.school as? SeatReservationsResult.Success ?: return true
    if (previous.date != date || latest.date != date || !previous.completePage || !latest.completePage) return true
    return workspace.officialOn(date).toSet() != observed.officialOn(date).toSet() ||
        workspace.localOn(date) != observed.localOn(date)
}
