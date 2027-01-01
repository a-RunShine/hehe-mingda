package edu.swun.aci.campus

import edu.swun.aci.campus.rooms.*
import edu.swun.aci.campus.bus.*
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ReadoutScopeTest {
    @Test fun scopeGuardPreservesOnlyMatchingFreshAndStaleFacts() {
        val query = EmptyRoomQuery(Campus.AIRPORT,LocalDate.of(2027,1,7),SlotRange(1,2))
        val board = EmptyRoomBoard.of(query.campus,query.date,query.slot,emptyList())
        val valid = listOf(Readout.Fresh(board),Readout.Stale(board,Duration.ofMinutes(3)))
        valid.forEach { assertSame(it,it.requireMatchingScope { b -> b.matches(query) }) }
        listOf(board.copy(campus=Campus.WUHOU),board.copy(date=query.date.plusDays(1)),board.copy(slot=SlotRange(3,4)))
            .forEach { wrong ->
                listOf(Readout.Fresh(wrong),Readout.Stale(wrong,Duration.ofMinutes(3))).forEach {
                    val rejected = it.requireMatchingScope { b -> b.matches(query) }
                    assertTrue(rejected is Readout.Failed)
                    assertEquals(ReadoutReason.CORRUPT, (rejected as Readout.Failed).reason)
                }
            }
        val missing: Readout<EmptyRoomBoard> = Readout.Missing(ReadoutReason.NO_DATA)
        val failed: Readout<EmptyRoomBoard> = Readout.Failed(ReadoutReason.SESSION)
        assertSame(missing,missing.requireMatchingScope { error("no payload") })
        assertSame(failed,failed.requireMatchingScope { error("no payload") })
    }

    @Test fun busDirectionDayAndMinuteAreAllRequired() {
        val query = BusQuery(BusDirection.AIRPORT_TO_WUHOU,BusDayType.WEEKDAY,LocalDateTime.of(2027,1,7,9,0))
        val board = BusBoardProjector.project(BusSchedule(emptyList()),query.direction,query.dayType,query.now)
        assertTrue(board.matches(query))
        assertFalse(board.copy(direction=query.direction.reversed).matches(query))
        assertFalse(board.copy(dayType=BusDayType.entries.first { it != query.dayType }).matches(query))
        assertFalse(board.copy(now=query.now.plusDays(1)).matches(query))
        assertFalse(board.copy(now=query.now.plusMinutes(1)).matches(query))
        assertTrue(board.copy(now=query.now.plusSeconds(15)).matches(query))
    }
}
