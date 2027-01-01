package edu.swun.aci.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real production host; freeze the Compose clock and examine rendered pixels, not animation flags. */
@RunWith(AndroidJUnit4::class)
class NavigationMotionBehaviorTest {
    @get:Rule val ui = createComposeRule()
    private val destination = mutableStateOf(MainTab.HOME)
    private val reduced = mutableStateOf(false)
    private val hits = mutableListOf<MainTab>()

    private fun show() {
        ui.setContent {
            Box(Modifier.size(144.dp).background(Color.Green).testTag("deck")) {
                TopTabHost(destination.value, reduced.value) { tab ->
                    val surface = when (tab) {
                        MainTab.HOME -> Color.Red
                        MainTab.SCHEDULE -> Color.White
                        MainTab.ME -> Color.Blue
                    }
                    Box(Modifier.fillMaxSize().background(surface).clickable { hits += tab })
                }
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
    }

    private fun pixel(): Color {
        val image = ui.onNodeWithTag("deck").captureToImage()
        return image.toPixelMap()[image.width / 2, image.height / 2]
    }

    private fun target(tab: MainTab) {
        ui.runOnIdle { destination.value = tab }
        ui.mainClock.advanceTimeByFrame()
    }

    @Test fun firstUnvisitedTabHasAnActualIntermediateFrameAndImmediateInput() {
        show()
        assertTrue(pixel().red > .98f)
        target(MainTab.ME)
        ui.mainClock.advanceTimeBy(64L)
        val mixed = pixel()
        assertTrue("expected both page colors, got $mixed", mixed.red in 0.02f..0.98f && mixed.blue in 0.02f..0.98f)
        assertTrue("must not flash the host's green background", mixed.green < .02f)
        ui.onNodeWithTag("deck").performTouchInput { click(center) }
        ui.runOnIdle { assertEquals(listOf(MainTab.ME), hits) }
        ui.mainClock.advanceTimeBy(900L)
        assertTrue(pixel().blue > .98f)
    }

    @Test fun reversingTheTransitionDoesNotFlashAnEndpoint() {
        show()
        target(MainTab.ME)
        ui.mainClock.advanceTimeBy(64L)
        val before = pixel()
        assertTrue(before.blue in 0.02f..0.98f)
        target(MainTab.HOME)
        val after = pixel()
        // Allow a regular 16ms frame, not a reset all the way to either endpoint.
        assertTrue("reversal jumped from $before to $after", abs(after.blue - before.blue) < .28f)
        ui.mainClock.advanceTimeBy(1_500L)
        assertTrue(pixel().red > .98f)
    }

    @Test fun turningMotionOffAndBackOnDuringAChangeDoesNotReplayOldFrames() {
        show()
        target(MainTab.ME)
        ui.mainClock.advanceTimeBy(32L)
        ui.runOnIdle { reduced.value = true }
        ui.mainClock.advanceTimeByFrame()
        assertTrue(pixel().blue > .98f)
        ui.runOnIdle { reduced.value = false }
        ui.mainClock.advanceTimeByFrame()
        assertTrue("must stay settled until another navigation action", pixel().blue > .98f)
    }
}
