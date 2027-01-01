package edu.swun.aci.app.ui.app.popup

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FloatingCardGrowthInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun sameCardGrowingFromOneRowToAScrollableListKeepsTheFooterTouchable() {
        lateinit var controller: PopupController
        var confirmed = 0
        val opening = FloatingCardRequest(
            objectId = "fixture.growing", title = "待处理", confirmLabel = "处理完成",
            growDownward = true, body = { Spacer(Modifier.height(64.dp)) },
            onConfirm = { confirmed++ },
        )
        ui.setContent {
            ParityAppFrame {
                val popups = LocalPopupController.current
                SideEffect { controller = popups }
            }
        }
        ui.runOnIdle { controller.show(opening) }
        val action = ui.onNodeWithText("处理完成")
        action.assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(controller.updateSameObject(opening.copy(
                body = { Spacer(Modifier.height(2_000.dp)) },
            )))
        }
        action.assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, confirmed) }
    }
}
