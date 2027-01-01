package edu.swun.aci.seat

import java.time.LocalDate

/** A dated, not-yet-ended personal reservation. Local receipts are not live campus status. */
data class SeatAgendaSegment(
    val startMinute: Int, val endMinute: Int, val seat: String?, val roomName: String?,
    val statusLabel: String, val official: Boolean, val roomId: Int? = null,
)

/** Read-only view, never persisted into the booking or attendance ledger. */
class SeatRecordBook private constructor(
    val school: SeatReservationsResult,
    val official: List<SeatReservationRecord>,
    private val device: Map<LocalDate, SeatTodayResult>,
) {
    val dates: List<LocalDate> = (official.mapNotNull { it.date } + device.keys).distinct().sortedDescending()
    fun officialOn(date: LocalDate?): List<SeatReservationRecord> = official.filter { it.date == date }
        .sortedBy { it.startMinute ?: Int.MAX_VALUE }

    /**
     * A read is scoped to the requested day. Missing, stale or ambiguous rows do not prove cancellation.
     * Exact bounds are deliberate: overlapping time or a matching seat label alone cannot confirm a receipt.
     */
    fun verifiedReceiptRow(segment: ReservationSegment): SeatReservationRecord? {
        val response = school as? SeatReservationsResult.Success ?: return null
        if (!response.completePage || response.date != segment.date) return null
        return matchingReceiptRow(segment, officialOn(segment.date))
    }

    private fun matchingReceiptRow(segment: ReservationSegment, rows: List<SeatReservationRecord>): SeatReservationRecord? {
        val id = segment.reserveId?.trim()?.takeIf(String::isNotEmpty)
        if (id != null) {
            if (official.any { it.reserveId?.trim() == id && it.date != segment.date }) return null
            rows.singleOrNull { it.reserveId?.trim() == id }?.let { row ->
                return row.takeIf { it.sameSlot(segment) && it.hasKnownBookingState }
            }
        }
        // With no stable ID on one side, use only a unique, already-accepted, still-active exact slot.
        // A terminal lookalike cannot cancel a newer booking with no ID.
        val exact = rows.singleOrNull { it.sameSlot(segment) } ?: return null
        return exact.takeIf { (id == null || it.reserveId.isNullOrBlank()) &&
            segment.status == SegmentStatus.RESERVED &&
            (it.status == SeatReservationRecord.STATUS_PENDING || it.isCheckedInStatus) }
    }

    private val SeatReservationRecord.hasKnownBookingState: Boolean get() =
        status == SeatReservationRecord.STATUS_PENDING || isCheckedInStatus || isFinishedStatus || isCancelledStatus

    private fun SeatReservationRecord.sameSlot(segment: ReservationSegment): Boolean =
        date == segment.date && roomId == segment.room.id && SeatNumbers.normalizeOrNull(seat.orEmpty()) == segment.seat &&
            startMinute == segment.startMinute && endMinute == segment.endMinute

    /** A local-only receipt is evidence of this device's attempt, not of an active school booking. */
    fun localOn(date: LocalDate): SeatTodayResult {
        val saved = device[date] ?: return SeatTodayResult.Missing
        if (saved !is SeatTodayResult.Present) return saved
        val record = saved.record
        val onDay = officialOn(date)
        val remaining = record.segments.filterNot { it.date == date && matchingReceiptRow(it, onDay) != null }
        return when {
            remaining.size == record.segments.size -> saved
            remaining.isEmpty() -> SeatTodayResult.Missing
            else -> SeatTodayResult.Present(record.copy(segments = remaining))
        }
    }

    /** All visible intervals, not one representative receipt per day. School identity takes precedence. */
    fun activeSegments(date: LocalDate, nowMinute: Int): List<SeatAgendaSegment> {
        val live = officialOn(date).mapNotNull { row ->
            if (row.status != SeatReservationRecord.STATUS_PENDING && !row.isCheckedInStatus) return@mapNotNull null
            val start = row.startMinute ?: return@mapNotNull null
            val end = row.endMinute ?: return@mapNotNull null
            if (start !in 0 until end || end > SeatRules.MINUTES_PER_DAY || end <= nowMinute) return@mapNotNull null
            SeatAgendaSegment(start, end, row.seat, row.roomId?.let { SeatAreas.byRoomIdOrNull(it)?.shortName } ?: row.roomName,
                row.statusLabel, true, row.roomId)
        }
        val local = (localOn(date) as? SeatTodayResult.Present)?.record?.segments.orEmpty()
            .filter { it.date == date && it.status.countsTowardsQuota && it.endMinute > nowMinute }
            .map { SeatAgendaSegment(it.startMinute, it.endMinute, it.seat, it.room.name,
                if (it.status == SegmentStatus.RESERVED) "本机回执" else "待核实", false, it.room.id) }
        return (live + local).sortedWith(compareBy({ it.startMinute }, { it.endMinute }, { it.seat }))
    }

    internal fun capacity(date: LocalDate): SeatQuota {
        val local = when (val day = device[date]) {
            is SeatTodayResult.Corrupt -> return SeatQuota.Unknown("当天预约回执无法读取")
            is SeatTodayResult.Present -> day.record.segments
            else -> emptyList()
        }
        // An ID claimed against different times/rooms is contradictory, not a free slot.
        if (local.any { segment -> segment.date == date && segment.status.countsTowardsQuota &&
                !segment.reserveId.isNullOrBlank() &&
                official.any { it.reserveId?.trim() == segment.reserveId.trim() && !it.sameSlot(segment) }
            }) return SeatQuota.Unknown("学校记录与本机回执不一致")
        val quota = SeatQuota.from(date, school, local)
        if (quota is SeatQuota.Unknown) return quota
        // IDs alone prove quota, not which hours are occupied. Conflicting duplicates stay unknown.
        if (officialOn(date).any { row ->
            !row.isFinishedStatus && !row.isCancelledStatus && (row.status == null ||
                row.startMinute == null || row.endMinute == null ||
                row.startMinute !in 0 until row.endMinute || row.endMinute > SeatRules.MINUTES_PER_DAY)
        }) return SeatQuota.Unknown("已有预约的状态或时段未核实")
        return quota
    }

    fun remainingQuota(date: LocalDate): Int? = (capacity(date) as? SeatQuota.Known)?.remaining

    /** Half-open free intervals in the user's agenda, not promises of available seats. */
    fun freeWindows(date: LocalDate, fromMinute: Int, untilMinute: Int): List<MinuteRange>? {
        val remaining = remainingQuota(date) ?: return null
        if (remaining == 0) return emptyList()
        val step = SeatRules.SLOT_MINUTES
        val first = ((fromMinute.coerceIn(0, SeatRules.MINUTES_PER_DAY) + step - 1) / step) * step
        val stop = untilMinute.coerceIn(0, SeatRules.MINUTES_PER_DAY) / step * step
        val taken = activeSegments(date, first)
        val free = mutableListOf<MinuteRange>()
        for (slot in first until stop step step) {
            if (taken.any { it.startMinute < slot + step && slot < it.endMinute }) continue
            if (free.lastOrNull()?.endMinute == slot) {
                free[free.lastIndex] = MinuteRange(free.last().startMinute, slot + step)
            } else free += MinuteRange(slot, slot + step)
        }
        return free
    }

    internal fun overlapMessage(date: LocalDate, start: Int, end: Int): String? =
        activeSegments(date, start).firstOrNull { it.startMinute < end }?.let {
            "与已有预约 ${SeatRules.formatMinute(it.startMinute)}–${SeatRules.formatMinute(it.endMinute)} 重叠，请换个时段"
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
