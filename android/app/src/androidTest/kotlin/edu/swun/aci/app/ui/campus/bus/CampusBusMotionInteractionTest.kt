package edu.swun.aci.app.ui.campus.bus

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusDirection
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CampusBusMotionInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun reverseAgainWhileLoadingAndDropLateResponseFromOldDirection() {
        val pending = CompletableDeferred<Unit>()
        val directions = mutableListOf<BusDirection>()
        val outward = BusDirection.AIRPORT_TO_WUHOU
        val loader = BusBoardLoader { query ->
            directions += query.direction
            if (query.direction == outward) {
                Readout.Missing(ReadoutReason.NO_DATA)
            } else {
                // An uncooperative source can still return after the user changes direction.
                withContext(NonCancellable) { pending.await() }
                Readout.Failed(ReadoutReason.TRANSPORT)
            }
        }
        ui.setContent {
            ParityAppFrame { CampusBusScreen(loader, fixedNow = LocalDateTime.of(2026, 12, 31, 9, 0)) }
        }
        ui.onNodeWithText("还没同步到校车时刻").assertExists()
        val control = ui.onNodeWithContentDescription("切换往返方向")
        val initialBounds = control.getUnclippedBoundsInRoot()
        fun assertAnchored() {
            val bounds = control.getUnclippedBoundsInRoot()
            assertEquals("top", initialBounds.top.value, bounds.top.value, 1f)
            assertEquals("bottom", initialBounds.bottom.value, bounds.bottom.value, 1f)
            assertEquals("left", initialBounds.left.value, bounds.left.value, 1f)
            assertEquals("right", initialBounds.right.value, bounds.right.value, 1f)
        }
        try {
            control.performClick()
            ui.onNodeWithText("正在读取校车时刻…").assertExists()
            control.assertIsEnabled()
            assertAnchored()
            // The return click must also work by touch, not only a semantics action.
            control.performTouchInput { click(center) }
            ui.onNodeWithText("还没同步到校车时刻").assertExists()
            assertAnchored()
        } finally {
            pending.complete(Unit)
        }
        ui.waitForIdle()
        ui.onNodeWithText("校车时刻获取失败").assertDoesNotExist()
        ui.onNodeWithText("还没同步到校车时刻").assertExists()
        ui.runOnIdle { assertEquals(listOf(outward, outward.reversed, outward), directions) }
    }
}
