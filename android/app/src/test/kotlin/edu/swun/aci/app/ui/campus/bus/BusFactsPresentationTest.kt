package edu.swun.aci.app.ui.campus.bus

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.bus.BusBoardProjector
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusSchedule
import java.time.Duration
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BusFactsPresentationTest {
    @Test fun staleEmptyScheduleIsUnknownWhileConfirmedEmptyStillReportsNoService() {
        val board = BusBoardProjector.project(BusSchedule(days = emptyList()), BusDirection.AIRPORT_TO_WUHOU,
            BusDayType.WEEKDAY, LocalDateTime.of(2026, 12, 31, 9, 0))
        val stale = busPageView(Readout.Stale(board, Duration.ofMinutes(45)))
        assertTrue(stale is BusPageView.Notice)
        assertEquals(BusNoticeAction.SYNC, (stale as BusPageView.Notice).action)
        val fresh = busPageView(Readout.Fresh(board)) as BusPageView.Content
        assertEquals("今日暂无校车班次", fresh.model.empty?.title)
    }
}
