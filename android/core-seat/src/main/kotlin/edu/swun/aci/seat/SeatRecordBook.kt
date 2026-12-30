package edu.swun.aci.seat

import java.time.LocalDate

/** Read-only view, never persisted into the booking or attendance ledger. */
class SeatRecordBook private constructor(
    val school: SeatReservationsResult,
    val official: List<SeatReservationRecord>,
    private val device: Map<LocalDate, SeatTodayResult>,
) {
    val dates: List<LocalDate> = (official.mapNotNull { it.date } + device.keys).distinct().sortedDescending()
    fun officialOn(date: LocalDate?): List<SeatReservationRecord> = official.filter { it.date == date }
        .sortedBy { it.startMinute ?: Int.MAX_VALUE }

    /** A local-only receipt is evidence of this device's attempt, not of an active school booking. */
    fun localOn(date: LocalDate): SeatTodayResult {
        val saved = device[date] ?: return SeatTodayResult.Missing
        if (saved !is SeatTodayResult.Present) return saved
        val record = saved.record
        val onDay = officialOn(date)
        val remaining = record.segments.filterNot { segment ->
            val id = segment.reserveId?.trim()?.takeIf { it.isNotEmpty() }
            if (id != null && onDay.any { it.reserveId == id }) true else {
                val candidate = onDay.singleOrNull { it.roomId == segment.room.id && it.seat == segment.seat &&
                    it.startMinute == segment.startMinute && it.endMinute == segment.endMinute }
                // A cancelled/older lookalike, or two different IDs, cannot invalidate a local receipt.
                candidate != null && (id == null || candidate.reserveId.isNullOrBlank()) &&
                    segment.status == SegmentStatus.RESERVED &&
                    (candidate.status == SeatReservationRecord.STATUS_PENDING || candidate.isCheckedInStatus)
            }
        }
        return when {
            remaining.size == record.segments.size -> saved
            remaining.isEmpty() -> SeatTodayResult.Missing
            else -> SeatTodayResult.Present(record.copy(segments = remaining))
        }
    }

    companion object {
        fun of(school: SeatReservationsResult, local: Map<LocalDate, SeatTodayResult>): SeatRecordBook {
            val rows = (school as? SeatReservationsResult.Success)?.reservations.orEmpty()
            val result = mutableListOf<SeatReservationRecord>()
            val seen = mutableMapOf<Pair<LocalDate?, String>, Int>()
            for (row in rows) {
                val id = row.reserveId?.trim()?.takeIf { it.isNotEmpty() }
                val key = id?.let { row.date to it }
                val index = key?.let(seen::get)
                if (index != null) {
                    if (result[index] != row) {
                        // A conflicting duplicate is not evidence of either attendance state.
                        val previous = result[index]
                        result[index] = previous.copy(
                            status = previous.status.takeIf { it == row.status },
                            statusName = previous.statusName.takeIf { previous.status == row.status && it == row.statusName },
                            roomName = previous.roomName.takeIf { it == row.roomName },
                            seat = previous.seat.takeIf { it == row.seat },
                            roomId = previous.roomId.takeIf { it == row.roomId },
                            startMinute = previous.startMinute.takeIf { it == row.startMinute },
                            endMinute = previous.endMinute.takeIf { it == row.endMinute },
                        )
                    }
                } else {
                    if (key == null && row.date != null && row.roomId != null && row.isUsableForMatch && row in result) continue
                    if (key != null) seen[key] = result.size
                    result += row
                }
            }
            return SeatRecordBook(school, result, local.filterValues { it != SeatTodayResult.Missing })
        }
    }
}
