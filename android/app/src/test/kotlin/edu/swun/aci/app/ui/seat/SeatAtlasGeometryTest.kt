package edu.swun.aci.app.ui.seat

import edu.swun.aci.seat.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SeatAtlasGeometryTest {
    @Test fun putsAll1206PointsInsideOverviewAndFindsTheSameKeyAtDetailOnNarrowAndWideScreens() {
        var count = 0
        for (area in SeatAreas.ALL) {
            count += area.points.size
            for ((w,h) in listOf(298f to 210f, 390f to 580f, 800f to 264f)) {
                val g = SeatAtlasGeometry(area,w,h,1f)
                for (p in area.points) {
                    val x = g.screenX(g.overview,p.x)
                    val y = g.screenY(g.overview,p.y)
                    assertTrue("${area.id} ${p.seatNum}", x in 0f..w && y in 0f..h)
                    val close = g.centerOn(p.x,p.y,g.detailScale)
                    val sx = g.screenX(close,p.x)
                    val sy = g.screenY(close,p.y)
                    assertTrue(sx in 0f..w && sy in 0f..h)
                    assertEquals("${area.id} #${p.seatNum}",p,g.nearest(close,sx,sy))
                }
            }
        }
        assertEquals(1206,count)
    }

    @Test fun overviewNeverSelectsATinySeatAndDetailsIgnoreBlankSpace() {
        val area = SeatAreas.SOUTHB_AREA
        val g = SeatAtlasGeometry(area,320f,475f,1f)
        val p = area.pointsBySeat.getValue("399")
        assertNull(g.nearest(g.overview, g.screenX(g.overview,p.x),g.screenY(g.overview,p.y)))
        val c = g.inspect(g.overview, g.screenX(g.overview,p.x),g.screenY(g.overview,p.y))
        assertTrue(g.canPick(c))
        assertEquals(p, g.nearest(c,g.screenX(c,p.x),g.screenY(c,p.y)))
        assertNull(g.nearest(c,-999999f,-999999f))
        assertEquals(AtlasRange(0f,0f,1f,1f),g.normalizedWindow(g.overview))
        val mini = g.normalizedWindow(c)
        assertTrue(mini.right-mini.left < .9f && mini.bottom-mini.top < .9f)
        assertEquals(g.overview, g.transform(c,140f,180f,-2000f,5000f,.0001f))
    }

    @Test fun zoomPreservesWorldPointUnderMovingFingersAwayFromBoundary() {
        val g = SeatAtlasGeometry(SeatAreas.SOUTHB_AREA,320f,480f,1f)
        val c = g.centerOn(650f,1600f,g.detailScale*.65f)
        val point = SeatPoint("fixture",650f,1600f)
        val x = g.screenX(c,point.x); val y = g.screenY(c,point.y)
        val next = g.transform(c,x,y,11f,-14f,1.2f)
        assertEquals(x+11f,g.screenX(next,point.x),.001f)
        assertEquals(y-14f,g.screenY(next,point.y),.001f)
    }

    @Test fun unknownNeverMeansOccupiedAndTomorrowRanksNeverImplyAvailability() {
        fun mark(kind: TodayCandidateKind?, queried: Boolean) = atlasMark(SeatMapMode.TODAY,kind,queried,null)
        assertEquals(AtlasMark.UNKNOWN,mark(null,false))
        assertEquals(AtlasMark.BLOCKED,mark(null,true))
        assertEquals(listOf(AtlasMark.FULL,AtlasMark.PARTIAL,AtlasMark.LATER),
            TodayCandidateKind.entries.map { mark(it,true) })
        assertEquals(AtlasMark.POSITION,atlasMark(SeatMapMode.TOMORROW,TodayCandidateKind.FULL,true,null))
        assertEquals(AtlasMark.SAVED,atlasMark(SeatMapMode.TOMORROW,null,false,2))
    }

    @Test fun equivalentWindowsShareABandAcrossRoomsButDifferentSplitsAndQuotaNeverDo() {
        val date = LocalDate.of(2027,1,11)
        val areas = listOf(SeatAreas.GARDEN_AREA, SeatAreas.SOUTHB_AREA)
        fun candidate(area: SeatArea, n: String, split: Boolean, gap: UncoveredReason? = null): TodaySeatCandidate {
            val key = SeatKey(area.roomId,n)
            val intervals = if (split) listOf(480 to 540,540 to 600) else listOf(480 to 600)
            return TodaySeatCandidate(key,TodayCandidateKind.FULL,480,600,
                intervals.map { (s,e) -> ReservationSegment(date,area.room,n,s,e) },
                gap?.let { listOf(UncoveredInterval(600,630,it)) }.orEmpty(), false,0)
        }
        val items = listOf(candidate(areas[0],"001",false), candidate(areas[1],"001",false),
            candidate(areas[0],"002",true),candidate(areas[0],"003",false,UncoveredReason.OVER_SEGMENT_LIMIT),
            candidate(areas[0],"004",false,UncoveredReason.NOT_AVAILABLE))
        val groups = recommendationBands(items)
        assertEquals(listOf(2,1,1,1),groups.map { it.size })
        assertEquals(items,groups.flatten())
        assertNotEquals(groups[0][0].key,groups[0][1].key)
    }
}
