package edu.swun.aci.app.ui.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.campus.calendar.CalendarBoardBuilder
import edu.swun.aci.campus.calendar.CalendarFeed
import edu.swun.aci.campus.calendar.CalendarSource
import edu.swun.aci.campus.calendar.CalendarScheduleTarget
import edu.swun.aci.campus.calendar.CalendarTerm
import java.time.Duration
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual AppRoot's route callback and destination UI; synthetic calendar and browser snapshots. */
@RunWith(AndroidJUnit4::class)
class CalendarRouteTargetUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun futureTermWeekTargetSurvivesActualCalendarToScheduleNavigation() {
        val autumn = CalendarTerm("2026-2027-1", "秋季示例学期", LocalDate.of(2026, 9, 7), 20)
        val spring = CalendarTerm("2026-2027-2", "春季示例学期", LocalDate.of(2027, 3, 1), 20)
        val source = CalendarSource(listOf(autumn, spring))
        val tab = mutableStateOf(MainTab.HOME)
        val state = mutableStateOf(navigationShellState(activeTermId = autumn.id))
        val targets = mutableListOf<CalendarScheduleTarget>()
        val actions = object : NavigationFixtureActions({ tab.value = it }) {
            override fun onOpenCalendarScheduleTarget(target: CalendarScheduleTarget) {
                targets += target
                val old = state.value
                state.value = old.copy(termBrowser = old.termBrowser.copy(
                    browsing = BrowsingUiState.Loading(target.termId, refreshing = false),
                    browsingWeek = target.week,
                ))
                tab.value = MainTab.SCHEDULE
            }
        }
        val builder: (edu.swun.aci.campus.calendar.CalendarQuery) ->
            edu.swun.aci.campus.Readout<edu.swun.aci.campus.calendar.CalendarBoard> = { q ->
            CalendarBoardBuilder.build(CalendarFeed.Loaded(source, Duration.ZERO), q)
        }
        compose.setContent {
            ParityAppFrame {
                AppRoot(state.value, tab.value, Overlay.NONE, actions,
                    meSubContent = { _, _, _ -> }, coldStart = false,
                    calendarBuild = builder, calendarToday = LocalDate.of(2026, 11, 2))
            }
        }
        compose.tapHomeCampusItem("校历")
        compose.onNodeWithText("秋季示例学期").performClick()
        compose.onNodeWithText("春季示例学期").assertExists()
        compose.onNode(hasText("15") and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("去课表查看第 3 周").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(CalendarScheduleTarget(3, spring.id, spring.name)), targets)
        }
        compose.onNodeWithText("校历").assertDoesNotExist()
        compose.onNode(hasText("课表") and hasClickAction()).assertIsSelected()
        compose.onNodeWithContentDescription("第 3 周，打开周次选择").assertExists()
        compose.onNodeWithText("正在预览", substring = true).assertExists()
    }
}
