package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.ui.app.motion.reflowSpring
import edu.swun.aci.signer.MapViewport
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic percentages only; no real school session, coordinates or submission. */
@RunWith(AndroidJUnit4::class)
class MapSheetCameraMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun actualPointerDownCancelsBeforeSlopAndDragRemainsResponsive() {
        val low = MapViewport.PROTOTYPE_ZOOM_MIN.toFloat()
        val high = MapViewport.PROTOTYPE_ZOOM_MAX.toFloat()
        val camera = MapSheetCamera(CampusMapPose(40f, 45f, low))
        val goal = CampusMapPose(65f, 65f, high)
        val base = MapViewport.prototype(390.0, 480.0)
        val spec = reflowSpring(0.001f)
        lateinit var scope: CoroutineScope
        ui.setContent {
            val owner = rememberCoroutineScope()
            SideEffect { scope = owner }
            Box(Modifier.fillMaxSize().testTag("synthetic-campus-map").mapSheetCameraGestures(camera, base))
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        ui.runOnUiThread { camera.locate(scope, goal, false, spec) }
        ui.mainClock.advanceTimeBy(80)
        val surface = ui.onNodeWithTag("synthetic-campus-map")
        surface.performTouchInput { down(center) }
        lateinit var held: CampusMapPose
        ui.runOnUiThread {
            held = camera.pose
            assertNotEquals(goal, held)
        }
        ui.mainClock.advanceTimeBy(1_400)
        ui.runOnUiThread { assertEquals(held, camera.pose) }
        surface.performTouchInput {
            moveTo(center + Offset(30f, -30f))
            moveTo(center + Offset(65f, -65f))
            up()
        }
        lateinit var dragged: CampusMapPose
        ui.runOnUiThread {
            dragged = camera.pose
            assertNotEquals(held, dragged)
        }
        ui.mainClock.advanceTimeBy(1_400)
        ui.runOnUiThread { assertEquals(dragged, camera.pose) }
    }

    @Test fun latestTargetAndFingerOwnTheSameAtomicCameraPose() {
        val low = MapViewport.PROTOTYPE_ZOOM_MIN.toFloat()
        val high = MapViewport.PROTOTYPE_ZOOM_MAX.toFloat()
        val camera = MapSheetCamera(CampusMapPose(40f, 45f, low))
        val a = CampusMapPose(65f, 65f, high)
        val b = CampusMapPose(25f, 35f, high)
        val base = MapViewport.prototype(390.0, 480.0)
        val spec = reflowSpring(0.001f)
        lateinit var scope: CoroutineScope
        ui.setContent { val owner = rememberCoroutineScope(); SideEffect { scope = owner } }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        ui.runOnUiThread { camera.locate(scope, a, immediate = false, spec = spec) }
        ui.mainClock.advanceTimeBy(80)
        ui.runOnUiThread {
            val mid = camera.pose
            assertTrue(mid.x > 40f && mid.x < a.x)
            assertTrue(mid.y > 45f && mid.y < a.y)
            assertTrue(mid.zoom > low && mid.zoom < high)
            val progress = (mid.x - 40f)/(a.x - 40f)
            assertEquals(progress, (mid.y - 45f)/(a.y - 45f), .0001f)
            assertEquals(progress, (mid.zoom - low)/(high - low), .0001f)
            camera.locate(scope, b, immediate = false, spec = spec)
            assertEquals(mid, camera.pose)
        }
        ui.mainClock.advanceTimeBy(80)
        lateinit var grabbed: CampusMapPose
        ui.runOnUiThread {
            val current = camera.pose.viewport(base)
            val factor = ((current.scale * 0.9).coerceIn(MapViewport.PROTOTYPE_ZOOM_MIN, MapViewport.PROTOTYPE_ZOOM_MAX)) / current.scale
            val expected = current.transformBy(150.0, 180.0, factor, panDX = 9.0, panDY = -7.0)
            camera.transform(base, 150.0, 180.0, 9.0, -7.0, 0.9)
            grabbed = camera.pose
            val actual = grabbed.viewport(base)
            assertEquals(expected.offsetX, actual.offsetX, .001)
            assertEquals(expected.offsetY, actual.offsetY, .001)
            assertEquals(expected.scale, actual.scale, .0001)
        }
        ui.mainClock.advanceTimeBy(1_400)
        ui.runOnUiThread {
            assertEquals(grabbed, camera.pose)
            val resized = MapViewport.prototype(720.0, 300.0)
            assertEquals(resized.focusOn(grabbed.x.toDouble(), grabbed.y.toDouble(), grabbed.zoom.toDouble()),
                camera.pose.viewport(resized))
            assertEquals(grabbed, camera.pose)
            camera.locate(scope, a, immediate = false, spec = spec)
            camera.locate(scope, b, immediate = true, spec = spec)
            assertEquals(b, camera.pose)
        }
        ui.mainClock.advanceTimeBy(1_400)
        ui.runOnUiThread { assertEquals(b, camera.pose) }
        ui.runOnUiThread { camera.locate(scope, a, immediate = false, spec = spec) }
        ui.mainClock.advanceTimeBy(48)
        ui.runOnUiThread {
            assertNotEquals(a, camera.pose)
            camera.settle()
            assertEquals(a, camera.pose)
        }
        ui.mainClock.advanceTimeBy(1_400)
        ui.runOnUiThread {
            assertEquals(a, camera.pose)
            camera.locate(scope, b, immediate = false, spec = spec)
        }
        ui.mainClock.advanceTimeBy(750)
        ui.runOnUiThread { assertEquals("last discrete target wins", b, camera.pose) }
    }
}
