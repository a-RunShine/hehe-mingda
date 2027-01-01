package edu.swun.aci.app.ui.app

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Saved-route behavior through the actual AppRoot/SecondaryPageHost, no school writes. */
@RunWith(AndroidJUnit4::class)
class RootRouteRestorationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun secondaryRouteAndScheduleRootSurviveSavedStateRestoration() {
        val tester = StateRestorationTester(compose)
        val tab = mutableStateOf(MainTab.SCHEDULE)
        val state = navigationShellState()
        val actions = NavigationFixtureActions { tab.value = it }
        tester.setContent {
            ParityAppFrame {
                AppRoot(state, tab.value, Overlay.NONE, actions,
                    meSubContent = { _, _, _ -> }, coldStart = false)
            }
        }
        compose.onNodeWithText("空教室").performTouchInput { click(center) }
        compose.onNodeWithText("空闲教室").assertIsDisplayed()
        tester.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("空闲教室").assertIsDisplayed()
        compose.onNode(hasText("课表") and hasClickAction()).performTouchInput { click(center) }
        compose.onNodeWithText("空闲教室").assertDoesNotExist()
        compose.onNode(hasText("课表") and hasClickAction()).assertIsSelected()
        compose.onNodeWithContentDescription("下一周").assertExists()
    }

    @Test fun sameRootExplicitReplacementRetiresItsOldSecondary() {
        val tab = mutableStateOf(MainTab.HOME)
        val epoch = mutableIntStateOf(0)
        val state = navigationShellState()
        val actions = NavigationFixtureActions { tab.value = it }
        compose.setContent {
            ParityAppFrame {
                AppRoot(state, tab.value, Overlay.NONE, actions,
                    meSubContent = { _, _, _ -> }, coldStart = false,
                    rootResetEpoch = epoch.intValue)
            }
        }
        compose.onNodeWithText("空教室").performScrollTo().performTouchInput { click(center) }
        compose.onNodeWithText("空闲教室").assertIsDisplayed()
        compose.runOnIdle { epoch.intValue++ } // fresh Home notification, tab remains Home
        compose.onNodeWithText("空闲教室").assertDoesNotExist()
        compose.onNode(hasText("首页") and hasClickAction()).assertIsSelected()
        compose.onAllNodesWithText("空教室").assertCountEquals(1)
    }
}
