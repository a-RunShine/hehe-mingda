package edu.swun.aci.campus.rooms

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.jwxt.JwxtTermParams
import edu.swun.aci.signer.TeachingWeek
import java.time.DayOfWeek
import java.time.LocalDate

/** The same proven teaching day selects both the school query and its local cache. */
class RoomTeachingDay internal constructor(
    val date: LocalDate,
    val term: JwxtTermParams,
    val week: Int,
) {
    val cachePartition: String get() = "${term.xnm}_${term.xqm}_$week"

    data class CalendarAnchor(val date: LocalDate, val term: String, val week: Int)

    companion object {
        suspend fun load(
            date: LocalDate,
            snapshot: CalendarAnchor?,
            maxWeeks: Int,
            read: suspend (RoomTeachingDay) -> Readout<EmptyRoomBoard>,
        ): Readout<EmptyRoomBoard> {
            val term = snapshot?.let { JwxtTermParams.fromTermId(it.term) }
            if (snapshot == null || term == null || maxWeeks !in 1..TeachingWeek.MAX_TEACHING_WEEK ||
                snapshot.week !in 1..maxWeeks) return Readout.Missing(ReadoutReason.NO_DATA)
            val firstMonday = snapshot.date.with(DayOfWeek.MONDAY).minusWeeks(snapshot.week.toLong() - 1)
            if (date.isBefore(firstMonday) || !date.isBefore(firstMonday.plusWeeks(maxWeeks.toLong()))) {
                return Readout.Missing(ReadoutReason.OUT_OF_SEMESTER)
            }
            return read(RoomTeachingDay(date, term, TeachingWeek.resolveFromTermStart(firstMonday, date, maxWeeks)))
        }
    }
}
