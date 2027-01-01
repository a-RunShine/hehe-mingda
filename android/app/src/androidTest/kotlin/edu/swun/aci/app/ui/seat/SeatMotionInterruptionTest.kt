package edu.swun.aci.app.ui.seat

import edu.swun.aci.app.ui.app.motion.reflowSpring
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.seat.SeatAreas
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatMotionInterruptionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun resizingAnInFlightLocateCompletesAndAnOverviewStillFitsTheNewViewport() {
        val area = SeatAreas.SOUTHB_AREA
        val p = area.pointsBySeat.getValue("391")
        val original = SeatAtlasGeometry(area, 390f, 550f, 1f)
        val resized = SeatAtlasGeometry(area, 390f, 620f, 1f)
        val lens = SeatMapLens()
        val spec = reflowSpring(0.001f)
        lateinit var scope: CoroutineScope
        ui.setContent { val owner = rememberCoroutineScope(); SideEffect { scope = owner } }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        ui.runOnUiThread {
            lens.resized(original, p)
            lens.fly(scope, original, original.centerOn(p.x, p.y, original.detailScale), false, spec)
        }
        ui.mainClock.advanceTimeBy(48)
        ui.runOnUiThread {
            assertTrue(lens.displayed(original).scale < original.detailScale)
            lens.resized(resized, p)
        }
        ui.mainClock.advanceTimeBy(750)
        ui.runOnUiThread {
            val camera = lens.displayed(resized)
            assertEquals(resized.detailScale, camera.scale, .001f)
            assertTrue(resized.isVisible(camera, p))
            assertEquals(p, resized.nearest(camera, resized.screenX(camera, p.x), resized.screenY(camera, p.y)))
            lens.fly(scope, resized, resized.overview, false, spec)
        }
        ui.mainClock.advanceTimeBy(48)
        val wider = SeatAtlasGeometry(area, 510f, 620f, 1f)
        ui.runOnUiThread { lens.resized(wider, p) }
        ui.mainClock.advanceTimeBy(750)
        ui.runOnUiThread { assertEquals(wider.overview, lens.displayed(wider)) }
    }

    @Test fun pointerTakesTheDisplayedFrameAndNoLaterFrameOverwritesIt() {
        val g = SeatAtlasGeometry(SeatAreas.SOUTHB_AREA, 390f, 480f, 1f)
        val lens = SeatMapLens()
        val p = g.area.pointsBySeat.getValue("399")
        val target = g.centerOn(p.x, p.y, g.detailScale)
        val spec = tween<Float>(200, easing = LinearEasing)
        lateinit var scope: CoroutineScope
        ui.setContent { val owner = rememberCoroutineScope(); SideEffect { scope = owner } }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        ui.runOnUiThread {
            lens.fly(scope, g, target, immediate = false, spec = spec)
            assertEquals(g.overview, lens.displayed(g))
        }
        ui.mainClock.advanceTimeBy(80)
        lateinit var grabbed: AtlasCamera
        ui.runOnUiThread {
            val mid = lens.displayed(g)
            assertTrue("expected actual intermediate camera, not a teleport: $mid", mid.scale > g.overview.scale && mid.scale < target.scale)
            grabbed = g.transform(mid, g.width / 2f, g.height / 2f, -9f, 6f, 1.1f)
            lens.place(g, grabbed)
        }
        ui.mainClock.advanceTimeBy(500)
        ui.runOnUiThread {
            assertEquals(grabbed, lens.displayed(g))
            assertEquals(grabbed, lens.intended(g))
            lens.fly(scope, g, g.overview, immediate = true, spec = spec)
            assertEquals("reduced motion changes without advancing the clock", g.overview, lens.displayed(g))
        }
    }
}
