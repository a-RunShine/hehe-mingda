package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real AppRoot and SecondaryPageHost, fake shell contents only. */
@RunWith(AndroidJUnit4::class)
class SecondaryRouteOwnershipUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun externalSwitchToMeClearsSecondaryAndNotificationKeepsNewDestination() {
        val tab = mutableStateOf(MainTab.HOME)
        val pending = mutableStateOf<MeSub?>(null)
        var consumed = 0
        val actions = NavigationFixtureActions { tab.value = it }
        val state = navigationShellState()
        compose.setContent {
            ParityAppFrame {
                AppRoot(
                    state = state, tab = tab.value, overlay = Overlay.NONE, actions = actions,
                    meSubContent = { sub, _, _ -> Text("测试二级页:${sub.name}") },
                    pendingSub = pending.value,
                    onPendingSubConsumed = { pending.value = null; consumed++ },
                    coldStart = false,
                )
            }
        }
        compose.onNodeWithText("空教室").performScrollTo().performTouchInput { click(center) }
        compose.onNodeWithText("空闲教室").assertIsDisplayed()

        compose.runOnIdle { tab.value = MainTab.ME }
        compose.onNodeWithText("空闲教室").assertDoesNotExist()
        compose.onNode(hasText("我的") and hasClickAction()).assertIsSelected().assertIsDisplayed()

        compose.onNode(hasText("首页") and hasClickAction()).performTouchInput { click(center) }
        compose.onNodeWithText("空教室").performScrollTo().performTouchInput { click(center) }
        compose.onNodeWithText("空闲教室").assertIsDisplayed()
        compose.runOnIdle { tab.value = MainTab.ME; pending.value = MeSub.ABOUT }
        compose.onNodeWithText("测试二级页:ABOUT").assertIsDisplayed()
        compose.onNodeWithText("空闲教室").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, consumed) }
        compose.onNode(hasText("我的") and hasClickAction()).performTouchInput { click(center) }
        compose.onNodeWithText("测试二级页:ABOUT").assertDoesNotExist()
        compose.onNode(hasText("我的") and hasClickAction()).assertIsSelected().assertIsDisplayed()

        compose.onNode(hasText("课表") and hasClickAction()).performTouchInput { click(center) }
        compose.onNodeWithText("空教室").performTouchInput { click(center) }
        compose.onNodeWithText("空闲教室").assertIsDisplayed()
        compose.onNode(hasText("课表") and hasClickAction()).performTouchInput { click(center) }
        compose.onNodeWithText("空闲教室").assertDoesNotExist()
        compose.onNode(hasText("课表") and hasClickAction()).assertIsSelected()
    }

    @Test fun retiredBackCallbackCannotPopReplacementRoute() {
        val nav = SecondaryNavigator()
        val captured = mutableMapOf<SecondaryPage, () -> Unit>()
        compose.setContent {
            ParityAppFrame {
                SecondaryPageHost(nav) { page, _, back ->
                    SideEffect { captured[page] = back }
                    Column {
                        Text("测试页面:${page.title}")
                        Button(onClick = back) { Text("测试返回") }
                    }
                }
            }
        }
        compose.runOnIdle { nav.open(MeSub.ACCOUNT) }
        compose.onNodeWithText("测试页面:账号状态").assertIsDisplayed()
        val oldBack = compose.runOnIdle { checkNotNull(captured[SecondaryPage.Me(MeSub.ACCOUNT)]) }
        compose.runOnIdle {
            nav.open(MeSub.APPEARANCE)
            oldBack() // the previously composed page's late callback
        }
        compose.onNodeWithText("测试页面:外观").assertIsDisplayed()
        compose.onNodeWithText("测试页面:账号状态").assertDoesNotExist()
        compose.onNodeWithText("测试返回").performTouchInput { click(center) }
        compose.runOnIdle { assertNull(nav.target) }
        compose.onNodeWithText("测试页面:外观").assertDoesNotExist()
    }

    @Test fun bottomTabsHaveOneSelectedSemanticTarget() {
        val selected = mutableStateOf(MainTab.HOME)
        val state = navigationShellState()
        val actions = NavigationFixtureActions { selected.value = it }
        compose.setContent {
            ParityAppFrame {
                AppRoot(state, selected.value, Overlay.NONE, actions,
                    meSubContent = { _, _, _ -> }, coldStart = false)
            }
        }
        MainTab.entries.forEach { tab ->
            compose.onAllNodesWithText(tab.label).assertCountEquals(1)
            compose.onNode(hasText(tab.label) and hasClickAction()).assertIsDisplayed()
        }
        compose.onNode(hasText("首页") and hasClickAction()).assertIsSelected()
        compose.onNode(hasText("我的") and hasClickAction()).performTouchInput { click(center) }
        compose.onNode(hasText("我的") and hasClickAction()).assertIsSelected()
        compose.onNode(hasText("首页") and hasClickAction()).assertIsNotSelected()
    }
}
