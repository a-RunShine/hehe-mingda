package edu.swun.aci.app.ui.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityFixture
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real pager and synthetic semester, with the host model independently observed. */
@RunWith(AndroidJUnit4::class)
class ScheduleWeekFeedbackTest {
    @get:Rule val ui = createComposeRule()

    @Test fun swipingBackToInitialWeekUpdatesCurrentHostAndLatestCallback() {
        val first = ParityFixture.WEEK
        val selected = mutableIntStateOf(first)
        val receiver = mutableIntStateOf(1)
        val callbacks = mutableListOf<Pair<Int, Int>>()
        val popups = PopupController()
        ui.setContent {
            MaterialTheme {
                val generation = receiver.intValue
                CompositionLocalProvider(LocalPopupController provides popups) {
                    ScheduleScreen(
                        semester = ParityFixture.semester, week = selected.intValue,
                        maxWeek = ParityFixture.MAX_WEEK, todayIndex = ParityFixture.TODAY_INDEX,
                        currentWeek = first, syncing = false, termName = ParityFixture.TERM,
                        onWeekChange = { week ->
                            callbacks += generation to week
                            selected.intValue = week
                        },
                        onJumpToday = { selected.intValue = first },
                    )
                }
            }
        }
        ui.waitForIdle()
        val pager = ui.onNodeWithTag("schedule-week-pager")
        ui.onNodeWithText("第 $first 周").assertExists()
        ui.onNodeWithText("回到本周").assertDoesNotExist()
        pager.performTouchInput {
            swipe(Offset(width * .82f, height * .25f), Offset(width * .18f, height * .25f), 400L)
        }
        ui.waitForIdle()
        ui.onNodeWithText("第 ${first + 1} 周").assertExists()
        ui.onNodeWithText("回到本周").assertExists()
        ui.runOnIdle {
            assertEquals(first + 1, selected.intValue)
            assertEquals(listOf(1 to first + 1), callbacks)
            receiver.intValue = 2
        }
        ui.waitForIdle()
        pager.performTouchInput {
            swipe(Offset(width * .18f, height * .25f), Offset(width * .82f, height * .25f), 400L)
        }
        ui.waitForIdle()
        ui.onNodeWithText("第 $first 周").assertExists()
        // A visual title alone can pass while the retained external week is still wrong.
        ui.runOnIdle {
            assertEquals("host week must follow the settled pager", first, selected.intValue)
            assertEquals("return event must reach the latest callback exactly once",
                listOf(1 to first + 1, 2 to first), callbacks)
        }
        ui.onNodeWithText("回到本周").assertDoesNotExist()
    }
}
