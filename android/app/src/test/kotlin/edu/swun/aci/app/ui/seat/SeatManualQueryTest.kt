package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SeatManualQueryTest {
    private val key = SeatQueryScope(LocalDate.of(2027, 1, 7), SeatMode.TODAY, 1, 1, 600, 840, setOf(SeatAreas.ALL.first().id), true)
    private val failure = SeatTodayQueryOutcome.Failed("synthetic")
    private fun result(day: LocalDate = key.date, segmentDate: LocalDate = day): SeatTodayQueryOutcome.Evaluated {
        val area = SeatAreas.ALL.first()
        val seat = SeatKey(area.roomId, "007")
        val segment = ReservationSegment(segmentDate, area.room, seat.seatNum, 600, 840)
        val candidate = TodaySeatCandidate(seat, TodayCandidateKind.FULL, 600, 840, listOf(segment), emptyList(), false, 0)
        return SeatTodayQueryOutcome.Evaluated(TodaySearchResult(day, StudyPeriod(600,840),600,listOf(candidate),
            emptyList(), emptyList(), emptyList(), listOf(area.id),0,4))
    }

    @Test fun allScopeDimensionsImmediatelyRetireLoadingAndResults() {
        val variants = listOf(key.copy(date=key.date.plusDays(1)), key.copy(mode=SeatMode.MANUAL_TOMORROW),
            key.copy(session=2), key.copy(agendaRevision=2), key.copy(start=630), key.copy(end=870),
            key.copy(areas=setOf("other")), key.copy(useNow=false))
        variants.forEach { other ->
            val owner = SeatManualQuery()
            val token = owner.begin(key)!!
            assertNull(owner.begin(key))
            assertSame(SeatManualQueryState.Idle, owner.current(other))
            assertFalse(owner.complete(token, other, failure))
            assertTrue(owner.complete(token, key, result()))
            assertSame(SeatManualQueryState.Idle, owner.current(other))
            assertFalse(owner.choose(other, result().result.full.single()))
        }
    }

    @Test fun abaAndDuplicateCompletionsCannotReplaceLatestRequest() {
        val owner = SeatManualQuery()
        val first = owner.begin(key)!!
        val other = key.copy(date=key.date.plusDays(1))
        val second = owner.begin(other)!!
        val newest = owner.begin(key)!!
        assertFalse(owner.complete(first,key,failure))
        assertFalse(owner.complete(second,key,failure))
        assertTrue(owner.complete(newest,key,result()))
        assertFalse(owner.complete(newest,key,failure))
        assertTrue(owner.choose(key,result().result.full.single()))
        assertNotNull((owner.current(key) as SeatManualQueryState.Result).selected)
        owner.clear()
        assertSame(SeatManualQueryState.Idle,owner.current(key))
    }

    @Test fun windowAndAreaArePayloadOwnershipNotMerelyRequestKeys() {
        val valid = result().result
        val other = SeatAreas.ALL.last()
        val wrongArea = valid.copy(knownAreas=listOf(other.id))
        val candidate = valid.full.single()
        val wrongSeat = candidate.copy(segments=candidate.segments.map { it.copy(seat="099") })
        val wrongWindow = valid.copy(window=StudyPeriod(660,900),effectiveStartMinute=660)
        listOf(wrongArea,wrongWindow,valid.copy(full=listOf(wrongSeat))).forEach { wrong ->
            val owner = SeatManualQuery()
            assertTrue(owner.complete(owner.begin(key)!!,key,SeatTodayQueryOutcome.Evaluated(wrong)))
            assertTrue((owner.current(key) as SeatManualQueryState.Result).outcome is SeatTodayQueryOutcome.Failed)
        }
        val blocked = valid.copy(window=StudyPeriod(570,600),effectiveStartMinute=600,full=emptyList(),nowNotBookableReason="not open")
        val owner = SeatManualQuery()
        assertTrue(owner.complete(owner.begin(key)!!,key,SeatTodayQueryOutcome.Evaluated(blocked)))
        assertTrue((owner.current(key) as SeatManualQueryState.Result).outcome is SeatTodayQueryOutcome.Evaluated)
    }

    @Test fun resultAndCandidateDateAreValidatedBeforeSelection() {
        listOf(result(day=key.date.minusDays(1)), result(segmentDate=key.date.plusDays(1))).forEach { invalid ->
            val owner = SeatManualQuery()
            assertTrue(owner.complete(owner.begin(key)!!,key,invalid))
            val state = owner.current(key) as SeatManualQueryState.Result
            assertTrue(state.outcome is SeatTodayQueryOutcome.Failed)
            assertNull(state.selected)
            assertFalse(owner.choose(key,invalid.result.full.single()))
        }
    }
}
