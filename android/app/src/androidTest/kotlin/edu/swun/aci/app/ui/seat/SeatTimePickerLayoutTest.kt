package edu.swun.aci.app.ui.seat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.seat.MinuteRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatTimePickerLayoutTest {
    @get:Rule val ui = createComposeRule()

    private fun tile(label: String) = ui.onNode(hasText(label) and hasClickAction())
    private val button get() = ui.onNodeWithText("确认时段")
    private val baselineHint get() = ui.onNodeWithText("点两格选连续时段")

    private fun show(now: Int = 0, windows: List<MinuteRange>? = null) {
        ui.setContent {
            ParityAppFrame {
                var open by remember { mutableStateOf(false) }
                var committed by remember { mutableStateOf(SeatTimeDraft(false, false, 540, 1020, emptySet())) }
                val selection = remember(open) { SeatTimeSelection() }
                var draft by remember(open) { mutableStateOf(committed) }
                Column {
                    Button(onClick = { open = true }) { Text("打开时间选择") }
                    Text("已应用 ${committed.startMinute}–${committed.endMinute}")
                }
                if (open) {
                    FinderSheet(FinderPanel.TIME, onClose = { open = false }, actions = {
                        SeatTimeFooter(draft, now, enabled = draft.valid(now),
                            selection = selection, conflict = false,
                            onApply = { committed = draft; open = false })
                    }) {
                        SeatTimeEditor(draft, now, freeWindows = windows, selection = selection,
                            onChange = { draft = it })
                    }
                }
            }
        }
        ui.onNodeWithText("打开时间选择").performClick()
        ui.waitForIdle()
    }

    @Test fun stickyHintAndApplyStayVisibleAsGridScrollsAndConfirmGetsRemainingWidth() {
        show()
        baselineHint.assertIsDisplayed()
        button.assertIsDisplayed()
        val before = button.getUnclippedBoundsInRoot()
        val summary = ui.onNodeWithText("09:00–17:00").getUnclippedBoundsInRoot()
        val fontScale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale
        if (fontScale <= 1.1f) {
            assertTrue("CTA uses all remaining row space", (before.right - before.left).value > (summary.right - summary.left).value * 1.55f)
        } else assertTrue("CTA remains a usable target", (before.right - before.left).value >= 47f)
        assertTrue("50dp CTA", (before.bottom - before.top).value >= 49f)
        val initialTile = tile("08:00–08:30").getUnclippedBoundsInRoot()
        assertTrue("48dp time target", (initialTile.bottom - initialTile.top).value >= 47f)
        tile("22:00–22:30").performScrollTo().assertIsDisplayed()
        button.assertIsDisplayed()
        baselineHint.assertIsDisplayed()
        assertEquals(before.top.value, button.getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test fun reversePickDoesNotCommitOnCloseAndSingleHalfHourApplies() {
        show()
        tile("14:00–14:30").performScrollTo().performClick()
        ui.onNodeWithText("再点一格，或确认这半小时").assertIsDisplayed()
        tile("10:30–11:00").performScrollTo().performClick()
        ui.onNodeWithText("10:30–14:30").assertIsDisplayed()
        baselineHint.assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭弹窗").performClick()
        ui.onNodeWithText("已应用 540–1020").assertIsDisplayed()
        ui.onNodeWithText("打开时间选择").performClick()
        ui.onNodeWithText("09:00–17:00").assertIsDisplayed()
        tile("22:00–22:30").performScrollTo().performClick()
        ui.onNodeWithText("再点一格，或确认这半小时").assertIsDisplayed()
        button.performClick()
        ui.onNodeWithText("已应用 1320–1350").assertIsDisplayed()
    }

    @Test fun occupiedHalfHourIsDisabledAndGapCannotBecomeSelected() {
        show(now = 601, windows = listOf(MinuteRange(600, 660), MinuteRange(720, 780)))
        ui.onNodeWithText("10:00–10:30").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithText("11:00–11:30").performScrollTo().assertIsNotEnabled()
        tile("10:30–11:00").performScrollTo().performClick()
        tile("12:30–13:00").performScrollTo().performClick()
        ui.onNodeWithText("不能跨过已占用时段，已从这一格重新选择").assertIsDisplayed()
        ui.onAllNodes(hasText("12:30–13:00") and hasClickAction()).assertCountEquals(1)
        tile("12:30–13:00").assertIsSelected()
        ui.onNodeWithText("11:00–11:30").assertIsNotSelected()
        button.performClick()
        ui.onNodeWithText("已应用 750–780").assertIsDisplayed()
    }
}
