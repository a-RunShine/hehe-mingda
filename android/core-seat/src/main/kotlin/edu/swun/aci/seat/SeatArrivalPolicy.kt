package edu.swun.aci.seat

import java.time.LocalDateTime

/** Local reminder zones, not school-issued proof of attendance. */
enum class LibraryArrivalZone(val label: String) {
    NORTH("北馆"), SOUTH("南馆"), CORRIDOR("二楼连廊");

    companion object {
        fun forRoom(roomId: Int): LibraryArrivalZone? = when (SeatAreas.byRoomIdOrNull(roomId)?.id) {
            "north-1f-zhulao", "north-2f-arc" -> NORTH
            "south-2f-a", "south-2f-b" -> SOUTH
            "corridor-2f" -> CORRIDOR
            else -> null
        }
    }
}

data class SeatArrivalTarget(
    val zone: LibraryArrivalZone,
    val group: SeatAttendanceGroup,
    val expiresAt: LocalDateTime,
) {
    // Only used for local notification deduplication; never a credential or evidence of arrival.
    val identity: String get() = "${group.date}:${group.room.id}:${group.seat}:${group.startMinute}:${group.endMinute}:${group.segments.first().reserveId.hashCode()}"
}

object SeatArrivalPolicy {
    /** Use the existing estimated reminder window, not an asserted school deadline. */
    fun targets(groups: List<SeatAttendanceGroup>, now: LocalDateTime): List<SeatArrivalTarget> =
        groups.mapNotNull { group ->
            val zone = LibraryArrivalZone.forRoom(group.room.id) ?: return@mapNotNull null
            if (group.segments.isEmpty() || group.segments.any {
                    it.status != SegmentStatus.RESERVED || it.reserveId.isNullOrBlank()
                }) return@mapNotNull null
            if (group.checkInStatus in setOf(CheckInStatus.CHECKED_IN, CheckInStatus.CHECK_IN_FAILED, CheckInStatus.MISSED) ||
                group.checkOutStatus == CheckOutStatus.CHECKED_OUT) return@mapNotNull null
            val start = group.date.atStartOfDay().plusMinutes(group.startMinute.toLong())
            val margin = SeatRules.FLEX_WINDOW_MINUTES.toLong()
            val end = start.plusMinutes(margin)
            if (now < start.minusMinutes(margin) || now >= end) return@mapNotNull null
            SeatArrivalTarget(zone, group, end)
        }.groupBy { it.zone }.values.mapNotNull { it.singleOrNull() }
}
