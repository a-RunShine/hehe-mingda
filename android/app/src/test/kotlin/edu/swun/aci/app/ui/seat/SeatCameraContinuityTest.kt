package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.SeatAreas
import org.junit.Assert.*
import org.junit.Test

class SeatCameraContinuityTest {
    @Test fun viewportResizeDoesNotThrowAwayZoomOrConfuseTheHitTest() {
        val area = SeatAreas.SOUTHB_AREA
        val before = SeatAtlasGeometry(area, 380f, 540f, 1f)
        val after = SeatAtlasGeometry(area, 380f, 450f, 1f)
        val p = area.pointsBySeat.getValue("399")
        val close = before.centerOn(p.x, p.y, before.detailScale)
        val restored = after.restore(before.bookmark(close))
        assertEquals(close.scale, restored.scale, 0.001f)
        assertTrue(after.canPick(restored))
        assertEquals(p, after.nearest(restored, after.project(restored, p).x, after.project(restored, p).y))
        assertEquals(after.overview, after.restore(before.bookmark(before.overview)))
    }

    @Test fun midFlightAndInterruptedReturnUseTheSameDisplayedCamera() {
        val area = SeatAreas.SOUTHB_AREA
        val g = SeatAtlasGeometry(area, 320f, 475f, 1f)
        val p = area.pointsBySeat.getValue("399")
        val target = g.centerOn(p.x, p.y, g.detailScale)
        val mid = g.between(g.overview, target, .55f)
        assertTrue(mid.scale > g.overview.scale && mid.scale < target.scale)
        assertEquals(mid, g.between(mid, g.overview, 0f))
        val returning = g.between(mid, g.overview, .3f)
        assertTrue(returning.scale < mid.scale && returning.scale > g.overview.scale)
        assertEquals(g.overview, g.between(mid, g.overview, 1f))
    }

    @Test fun everySeatStaysPickableAcrossActionDockAndRotationSizes() {
        var checked = 0
        for (area in SeatAreas.ALL) {
            val original = SeatAtlasGeometry(area, 390f, 540f, 2f)
            for ((width, height) in listOf(390f to 390f, 320f to 440f, 620f to 260f)) {
                val next = SeatAtlasGeometry(area, width, height, 2f)
                for (seat in area.points) {
                    val camera = original.centerOn(seat.x, seat.y, original.detailScale)
                    val restored = next.restore(original.bookmark(camera), keepVisible = seat)
                    val x = next.project(restored, seat).x
                    val y = next.project(restored, seat).y
                    assertTrue("in frame: ${area.id} #${seat.seatNum}", x in 0f..width && y in 0f..height)
                    assertEquals("key: ${area.id} #${seat.seatNum}", seat, next.nearest(restored, x, y))
                    checked++
                }
            }
        }
        assertEquals(1206 * 3, checked)
    }
}
