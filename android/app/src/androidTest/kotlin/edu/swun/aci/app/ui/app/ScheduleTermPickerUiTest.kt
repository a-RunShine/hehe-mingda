package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.data.ScheduleTermCatalog
import edu.swun.aci.app.data.ScheduleTermChoice
import edu.swun.aci.app.data.TermBrowserState
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.app.ui.app.popup.PopupHost
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScheduleTermPickerUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun openPickerUpdatesAndSelectsNextTermWithoutReopening() {
        val current = "2026-2027-1"
        val state = mutableStateOf(TermBrowserState(
            activeTermId = current,
            termChoices = listOf(ScheduleTermChoice(current, "本学期", true)),
        ))
        val popups = PopupController()
        var selected: String? = null
        Palettes.current = Palettes.Light
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPopupController provides popups) {
                    Box(Modifier.fillMaxSize()) { PopupHost(popups) }
                }
            }
        }
        compose.runOnIdle {
            popups.show(scheduleTermPickerRequest(
                state = { state.value },
                onSelect = { selected = it },
                onRefresh = {},
            ))
        }
        compose.onNodeWithText("本学期（当前在读）").assertIsDisplayed()
        compose.runOnIdle {
            state.value = state.value.copy(termChoices = ScheduleTermCatalog.choices(listOf(current), current))
        }
        compose.onNodeWithText("2026-2027 第2学期").assertIsDisplayed()
        compose.onNodeWithText("2026-2027 第2学期").performClick()
        compose.runOnIdle { assertEquals("2026-2027-2", selected) }
    }
}
