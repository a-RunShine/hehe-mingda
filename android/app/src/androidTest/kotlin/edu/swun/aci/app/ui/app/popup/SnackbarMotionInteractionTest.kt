package edu.swun.aci.app.ui.app.popup

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnackbarMotionInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun replacedActionIsGoneAndNewActionWorksWhileCardResizes() {
        val host = SnackbarController()
        var oldActions = 0
        var newActions = 0
        ui.setContent { ParityAppFrame { SnackbarHost(host) } }
        ui.mainClock.autoAdvance = false
        ui.runOnIdle { host.show("短消息", "旧操作", { oldActions++ }) }
        ui.mainClock.advanceTimeBy(400)
        ui.runOnIdle {
            host.show("这是一条会在小屏幕上换行的消息。".repeat(4), "新操作", { newActions++ })
        }
        ui.mainClock.advanceTimeByFrame()
        ui.onNodeWithText("旧操作").assertDoesNotExist()
        ui.onNodeWithText("新操作").assertIsEnabled().performClick()
        ui.runOnIdle {
            assertEquals(0, oldActions)
            assertEquals(1, newActions)
            assertEquals(null, host.current)
        }
    }
}
