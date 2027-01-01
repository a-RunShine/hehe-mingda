package edu.swun.aci.app.ui.app.popup

import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.parity.ParityAppFrame
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PopupMorphMotionInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun reEnablingMotionDoesNotReplayMorphOfAnAlreadyOpenCard() {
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
        lateinit var controller: PopupController
        var floatingCardFits = false
        val observedReduced = AtomicBoolean(false)
        val hidden = AtomicBoolean(false)
        val starts = AtomicInteger(0)
        ui.setContent {
            ParityAppFrame {
                val popups = LocalPopupController.current
                val reduced = rememberReducedMotion()
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val insets = WindowInsets.safeDrawing.asPaddingValues()
                    val direction = LocalLayoutDirection.current
                    val width = (maxWidth - insets.calculateLeftPadding(direction) - insets.calculateRightPadding(direction)).value
                    val height = (maxHeight - insets.calculateTopPadding() - insets.calculateBottomPadding()).value
                    SideEffect {
                        controller = popups
                        observedReduced.set(reduced)
                        floatingCardFits = FloatingCardLayoutPolicy.resolve(width, height) == FloatingCardLayout.FLOATING_CARD
                    }
                }
            }
        }
        ui.waitForIdle()
        assumeTrue("Requires viewport wide enough for morph rather than compact sheet", floatingCardFits)
        ui.runOnIdle {
            controller.show(FloatingCardRequest(
                objectId = "fixture.morph",
                title = "动效设置变更",
                entry = PopupEntry.VISIBLE_TRIGGER,
                trigger = PopupTrigger(bounds = { Rect(20f, 120f, 200f, 200f) }, onMorphVisibility = {
                    hidden.set(it)
                    if (it) starts.incrementAndGet()
                }),
            ))
        }
        ui.waitForIdle()
        assertTrue(hidden.get())
        assertEquals(1, starts.get())
        ui.mainClock.autoAdvance = false
        fun awaitObserved(expected: Boolean) {
            ui.waitUntil(2_000) {
                ui.mainClock.advanceTimeByFrame()
                observedReduced.get() == expected
            }
            ui.mainClock.advanceTimeByFrame()
        }
        try {
            command("settings put global animator_duration_scale 0")
            awaitObserved(true)
            assertFalse("disabling motion terminates the active morph", hidden.get())
            ui.onNodeWithText("动效设置变更").assertExists()
        } finally {
            if (initial == null) command("settings delete global animator_duration_scale")
            else command("settings put global animator_duration_scale 1")
        }
        awaitObserved(false)
        ui.mainClock.advanceTimeBy(450)
        assertEquals("existing card must not morph again on settings restore", 1, starts.get())
        assertFalse(hidden.get())
        ui.onNodeWithText("动效设置变更").assertExists()
    }
}
