package edu.swun.aci.app.ui.app.popup

import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.parity.ParityAppFrame
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BottomSheetMotionInteractionTest {
    @get:Rule val ui = createComposeRule()

    private val grip get() = ui.onNodeWithTag("popup-sheet-grip", useUnmergedTree = true)
    private fun top() = grip.getUnclippedBoundsInRoot().top.value

    private val observedReduced = AtomicReference<Boolean?>(null)

    private fun show(reducedMotion: Boolean?) {
        val request = BottomSheetRequest("fixture.sheet", "测试弹层", content = { Spacer(Modifier.height(140.dp)) })
        ui.setContent {
            ParityAppFrame {
                val reduced = reducedMotion ?: rememberReducedMotion()
                SideEffect { observedReduced.set(reduced) }
                PopupBottomSheet(request, visible = true, reducedMotion = reduced, onDismiss = {})
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
    }

    private fun hold(distanceDp: Int = 45) {
        grip.performTouchInput {
            down(center)
            moveBy(Offset(0f, distanceDp.dp.toPx()), delayMillis = 120)
        }
        ui.mainClock.advanceTimeByFrame()
    }

    private fun release() {
        grip.performTouchInput { advanceEventTime(200); up() }
        ui.mainClock.advanceTimeByFrame()
    }

    @Test fun shortDragReturnsThroughIntermediateGeometryInsteadOfJumpingOnRelease() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        assumeTrue("Run motion trajectory at the normal animator scale",
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 1f)
        show(reducedMotion = false)
        val origin = top()
        hold()
        val held = top()
        assertTrue("drag must follow finger: origin=$origin held=$held", held > origin + 10f)
        release()
        val first = top()
        ui.mainClock.advanceTimeBy(48)
        val middle = top()
        ui.mainClock.advanceTimeBy(320)
        val end = top()
        assertTrue("release must start near the displayed position: $held -> $first -> $middle -> $end",
            first > origin + 3f && first <= held + 1f && middle in (origin + .5f)..(first - .5f))
        assertEquals(origin, end, 1f)
    }

    @Test fun sameSheetReopenedBeforeDismissalSettlesAtItsOriginalPosition() {
        val visible = mutableStateOf(true)
        val request = BottomSheetRequest("fixture.same", "同一弹层", content = { Spacer(Modifier.height(185.dp)) })
        ui.setContent {
            ParityAppFrame {
                PopupBottomSheet(request, visible = visible.value, reducedMotion = false) { visible.value = false }
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        val origin = top()
        hold(distanceDp = 135)
        release()
        ui.runOnIdle {
            assertEquals(false, visible.value)
            visible.value = true
        }
        ui.mainClock.advanceTimeBy(650)
        assertEquals("reopened sheet must not retain the previous drag offset", origin, top(), 1f)
    }

    @Test fun dismissalCallbackCanReopenExactSameRequestBeforeAnyHostRecomposition() {
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        assumeTrue("Run motion trajectory at normal animator scale",
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 1f)
        lateinit var controller: PopupController
        lateinit var request: BottomSheetRequest
        var dismissals = 0
        ui.setContent {
            ParityAppFrame {
                val popups = LocalPopupController.current
                SideEffect { controller = popups }
            }
        }
        ui.runOnIdle {
            request = BottomSheetRequest("fixture.sync-reopen", "同步重开", content = {
                Spacer(Modifier.height(185.dp))
            }, onDismiss = {
                dismissals++
                controller.show(request)
            })
            controller.show(request)
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        val origin = top()
        hold(distanceDp = 135)
        release()
        ui.mainClock.advanceTimeBy(650)
        ui.runOnIdle {
            assertEquals(1, dismissals)
            assertEquals(request, controller.current)
        }
        assertEquals("same-frame reopen must settle without a visible=false frame", origin, top(), 1f)
    }

    @Test fun systemMotionToggleReachesAnAlreadyOpenSheetAndInterruptsItsReturn() {
        // Change one setting on a disposable emulator only. Never change a person's device.
        assumeTrue("Requires emulator", Build.HARDWARE in setOf("ranchu", "goldfish") ||
            Build.MODEL.startsWith("sdk_gphone"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val initial = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        assumeTrue("Requires default/1x", initial == null || initial.toFloatOrNull() == 1f)
        fun command(command: String) {
            val result = instrumentation.uiAutomation.executeShellCommand(command)
            ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { it.readText() }
        }
        fun awaitObserved(expected: Boolean) {
            ui.waitUntil(2_000) {
                ui.mainClock.advanceTimeByFrame()
                observedReduced.get() == expected
            }
        }
        show(reducedMotion = null)
        assertEquals(false, observedReduced.get())
        val origin = top()
        hold()
        release()
        assertTrue(top() > origin + 3f)
        try {
            command("settings put global animator_duration_scale 0")
            awaitObserved(true)
            ui.mainClock.advanceTimeByFrame()
            assertEquals(origin, top(), 1f)
        } finally {
            if (initial == null) command("settings delete global animator_duration_scale")
            else command("settings put global animator_duration_scale 1")
        }
        awaitObserved(false)
    }

    @Test fun reducedMotionStillTracksTouchButSnapsAtRelease() {
        show(reducedMotion = true)
        val origin = top()
        hold()
        assertTrue(top() > origin + 10f)
        release()
        assertEquals(origin, top(), 1f)
    }
}
