package edu.swun.aci.app.ui.app.hehe

import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HeheArchPeekMotionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun interruptingTheCompletionBlinkDoesNotLeaveTheNextPullClosedEyed() {
        val scale = Settings.Global.getFloat(
            InstrumentationRegistry.getInstrumentation().targetContext.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        )
        assumeTrue("The test needs an intermediate blink frame (1x)", scale == 1f)
        val refreshing = mutableStateOf(false)
        val reduced = mutableStateOf(false)
        val fraction = mutableStateOf(1f)
        ui.setContent {
            ParityAppFrame {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    HeheArchPeek(
                        pullFraction = fraction.value,
                        refreshing = refreshing.value,
                        reducedMotion = reduced.value,
                        modifier = Modifier.testTag("peek"),
                    )
                }
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        fun eyes(): IntArray {
            val bitmap = ui.onNodeWithTag("peek").captureToImage().asAndroidBitmap()
            // Crop out the position-independent shadow and compare the actual eye artwork.
            val left = (bitmap.width * .18f).toInt()
            val top = (bitmap.height * .50f).toInt()
            val width = (bitmap.width * .64f).toInt()
            val height = (bitmap.height * .28f).toInt()
            return IntArray(width * height).also {
                bitmap.getPixels(it, 0, width, left, top, width, height)
            }
        }
        val original = eyes()
        assertTrue("The capture must contain drawn artwork", original.toSet().size > 2)
        ui.runOnIdle { refreshing.value = true }
        ui.mainClock.advanceTimeBy(64L)
        ui.runOnIdle { refreshing.value = false }
        ui.mainClock.advanceTimeBy(80L)
        assertFalse("An interrupted blink needs a genuinely changed image", original.contentEquals(eyes()))

        ui.runOnIdle { reduced.value = true }
        ui.mainClock.advanceTimeBy(64L)
        assertTrue("Remove the cancelled blink immediately", original.contentEquals(eyes()))
        ui.runOnIdle { fraction.value = 0f }
        ui.mainClock.advanceTimeByFrame()
        ui.onNodeWithTag("peek").assertDoesNotExist()

        ui.runOnIdle {
            reduced.value = false
            fraction.value = 1f
        }
        ui.mainClock.advanceTimeBy(64L)
        assertTrue("A new pull must not resume old expression", original.contentEquals(eyes()))
    }
}
