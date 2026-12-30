package edu.swun.aci.seat

import java.time.LocalDate

/** Quota for the target date. Unknown is intentionally not zero. */
internal sealed interface SeatQuota {
    data class Known(val used: Int) : SeatQuota {
        val remaining: Int get() = (SeatRules.MAX_SIMULTANEOUS_RESERVATIONS - used).coerceAtLeast(0)
    }
    data class Unknown(val reason: String) : SeatQuota

    companion object {
        fun from(date: LocalDate, response: SeatReservationsResult, local: List<ReservationSegment>): SeatQuota {
            val rows = when (response) {
                is SeatReservationsResult.SessionExpired -> return Unknown("登录已过期，请重新登录超星")
                is SeatReservationsResult.TransportFailed -> return Unknown("预约列表未获取，请检查网络")
                is SeatReservationsResult.BusinessError -> return Unknown("预约列表未核实，请在学习通检查已有预约")
                is SeatReservationsResult.Success -> {
                    if (response.date != date || !response.completePage) {
                        return Unknown("预约列表可能不完整，请在学习通检查已有预约")
                    }
                    response.reservations
                }
            }
            val active = mutableListOf<Identity>()
            val terminal = mutableListOf<Identity>()
            for (row in rows) {
                val ended = row.isFinishedStatus || row.isCancelledStatus
                if (row.date != null && row.date != date) continue
                if (ended && row.date == null) continue
                if (row.date == null) return Unknown("存在日期未核实的预约，请在学习通查看")
                val isActive = row.status == SeatReservationRecord.STATUS_PENDING || row.isCheckedInStatus
                if (!ended && !isActive) return Unknown("存在状态未核实的预约，请在学习通查看")
                val identity = Identity.of(row)
                if (!identity.usable) {
                    // A terminal record with no identity cannot free a local ledger slot.
                    if (ended) continue
                    return Unknown("存在无法区分的预约，请在学习通查看")
                }
                val target = if (ended) terminal else active
                val opposite = if (ended) active else terminal
                if (opposite.any { it.same(identity) }) {
                    return Unknown("预约状态不一致，请在学习通查看")
                }
                target.addDistinct(identity)
            }
            val all = active.toMutableList()
            // Local writes may have succeeded before the server list refreshes. Keep them counted.
            for (segment in local) {
                if (segment.date != date || !segment.status.countsTowardsQuota) continue
                val identity = Identity.of(segment)
                if (segment.status == SegmentStatus.RESERVED && identity.id != null &&
                    terminal.any { it.id == identity.id }
                ) continue
                all.addDistinct(identity)
            }
            return Known(all.size)
        }
    }
}

private fun MutableList<Identity>.addDistinct(identity: Identity) {
    val index = indexOfFirst { it.same(identity) }
    if (index < 0) {
        add(identity)
    } else if (get(index).id == null && identity.id != null) {
        // Enrich the fallback identity, so a later distinct server ID is not collapsed.
        this[index] = identity
    }
}

private data class ExactReservation(val roomId: Int, val seat: String, val start: Int, val end: Int)
private data class Identity(val id: String?, val exact: ExactReservation?) {
    val usable: Boolean get() = id != null || exact != null

    /** Distinct server IDs remain distinct; fallback requires exact room/seat/both time endpoints. */
    fun same(other: Identity): Boolean =
        if (id != null && other.id != null) id == other.id
        else exact != null && exact == other.exact

    companion object {
        fun of(row: SeatReservationRecord): Identity {
            val room = row.roomId
            val seat = row.seat?.let { SeatNumbers.normalizeOrNull(it) }
            val start = row.startMinute
            val end = row.endMinute
            val exact = if (room != null && seat != null && start != null && end != null && start < end) {
                ExactReservation(room, seat, start, end)
            } else null
            return Identity(row.reserveId?.trim()?.takeIf { it.isNotEmpty() }, exact)
        }

        fun of(segment: ReservationSegment): Identity = Identity(
            segment.reserveId?.trim()?.takeIf { it.isNotEmpty() },
            ExactReservation(segment.room.id, segment.seat, segment.startMinute, segment.endMinute),
        )
    }
}
