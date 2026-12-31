package edu.swun.aci.seat

import java.time.LocalDate

/** Evidence for one submitted segment, not a general display/status matcher.
 * Absent permits an existing recovery path to retry, so ambiguous evidence must not be called absent.
 */
internal sealed interface SeatReservationEvidence {
    data class Found(val row: SeatReservationRecord) : SeatReservationEvidence
    data object Absent : SeatReservationEvidence
    data object Unknown : SeatReservationEvidence
}

internal fun SeatReservationsResult.Success.evidenceFor(
    targetDate: LocalDate,
    segment: ReservationSegment,
): SeatReservationEvidence {
    if (!completePage || date != targetDate || segment.date != targetDate) return SeatReservationEvidence.Unknown
    val expectedId = segment.reserveId?.trim()?.takeIf(String::isNotEmpty)
    val wantedSeat = SeatNumbers.normalizeOrNull(segment.seat) ?: return SeatReservationEvidence.Unknown
    val relevant = reservations.filter { row ->
        if (expectedId != null && row.reserveId?.trim() == expectedId) return@filter true
        if (row.date != null && row.date != targetDate || row.roomId != null && row.roomId != segment.room.id) return@filter false
        val seat = row.seat?.let(SeatNumbers::normalizeOrNull)
        if (seat != null && seat != wantedSeat) return@filter false
        val start = row.startMinute
        val end = row.endMinute
        start == null || end == null || end <= start || (start < segment.endMinute && segment.startMinute < end)
    }
    if (relevant.isEmpty()) return SeatReservationEvidence.Absent

    fun SeatReservationRecord.active() = status == SeatReservationRecord.STATUS_PENDING || isCheckedInStatus
    fun SeatReservationRecord.exact() = date == targetDate && roomId == segment.room.id &&
        seat?.let(SeatNumbers::normalizeOrNull) == wantedSeat &&
        startMinute == segment.startMinute && endMinute == segment.endMinute
    val active = relevant.filter { it.active() }
    val ids = active.map { it.reserveId?.trim()?.takeIf(String::isNotEmpty) }.distinct()
    val id = ids.singleOrNull() ?: return SeatReservationEvidence.Unknown
    if (expectedId != null && id != expectedId || active.any { !it.exact() }) return SeatReservationEvidence.Unknown

    // A returned ID that also appears on another date/seat, or with a conflicting/unknown state,
    // cannot identify this attempt. Different, explicitly terminal IDs are historical only.
    val sameIdRows = reservations.filter { it.reserveId?.trim() == id }
    if (sameIdRows.any { !it.active() || !it.exact() } || relevant.any {
            !it.active() && ((!it.isFinishedStatus && !it.isCancelledStatus) || it.reserveId.isNullOrBlank())
        }) return SeatReservationEvidence.Unknown
    return SeatReservationEvidence.Found(active.first().copy(reserveId = id))
}
