package edu.swun.aci.campus.rooms

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.rooms.RoomTeachingDay.CalendarAnchor
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

class RoomTeachingDayTest {
    private val day = LocalDate.of(2027, 1, 3) // Sunday in recorded week 17
    private fun snapshot(week: Int = 17, term: String = "2026-2027-1") =
        CalendarAnchor(day, term, week)
    private val empty = Readout.Fresh(EmptyRoomBoard(Campus.AIRPORT, day, SlotRange(1,2), emptyList()))

    @Test fun missingOrUnusableCalendarNeverCallsCacheOrSchool() = runBlocking {
        for (bad in listOf(null, snapshot(0), snapshot(21), snapshot(term = ""))) {
            assertEquals(Readout.Missing<EmptyRoomBoard>(ReadoutReason.NO_DATA),
                RoomTeachingDay.load(day, bad, 20) { error("must not consult reader") })
        }
    }

    @Test fun eitherSideOfProvenSemesterDoesNotClampToFirstOrLastWeek() = runBlocking {
        for (out in listOf(day.minusWeeks(17), day.plusWeeks(4))) {
            assertEquals(Readout.Missing<EmptyRoomBoard>(ReadoutReason.OUT_OF_SEMESTER),
                RoomTeachingDay.load(out, snapshot(), 20) { error("must not consult reader") })
        }
    }

    @Test fun correctTermAndWeekAreResolvedInBothDirectionsAndCorrectionsCannotReusePreviousCache() = runBlocking {
        suspend fun resolve(date: LocalDate, snap: CalendarAnchor): RoomTeachingDay {
            var answer: RoomTeachingDay? = null
            assertEquals(empty, RoomTeachingDay.load(date, snap, 20) { answer = it; empty })
            return answer!!
        }
        val sunday = resolve(day, snapshot())
        assertEquals(17, sunday.week)
        assertEquals(16, resolve(day.minusWeeks(1), snapshot()).week)
        val monday = resolve(day.plusDays(1), snapshot())
        assertEquals(18, monday.week)
        assertEquals("2026", monday.term.xnm)
        assertEquals("3", monday.term.xqm)
        val corrected = resolve(day, snapshot(16))
        assertNotEquals(sunday.cachePartition, corrected.cachePartition)
        assertNotEquals(sunday.cachePartition, resolve(day, snapshot(term = "2026-2027-2")).cachePartition)
    }

    @Test fun actualTermSuppliedBySchoolBeatsFebruaryCalendarHeuristic() = runBlocking {
        val lateTerm = LocalDate.of(2027,2,1)
        val snap = CalendarAnchor(lateTerm,"2026-2027-1",20)
        assertEquals(empty, RoomTeachingDay.load(lateTerm, snap, 20) {
            assertEquals("3", it.term.xqm)
            assertEquals(20, it.week)
            empty
        })
    }
}
