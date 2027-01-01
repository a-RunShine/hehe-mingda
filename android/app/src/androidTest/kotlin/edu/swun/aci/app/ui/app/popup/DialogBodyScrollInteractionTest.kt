package edu.swun.aci.app.ui.app.popup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DialogBodyScrollInteractionTest {
    @get:Rule val ui = createComposeRule()

    @Test fun longCustomBodyScrollsToItsLastRowWhileConfirmRemainsTouchable() {
        lateinit var controller: PopupController
        var confirmed = 0
        ui.setContent {
            ParityAppFrame {
                val popups = LocalPopupController.current
                SideEffect { controller = popups }
            }
        }
        ui.runOnIdle {
            controller.show(DialogRequest(
                objectId = "fixture.form", title = "选项", message = "请选择",
                body = {
                    Column {
                        Text("首项")
                        Spacer(Modifier.height(2_000.dp))
                        Text("末项")
                    }
                },
                confirmLabel = "确认表单", onConfirm = { confirmed++ },
            ))
        }
        val footer = ui.onNodeWithText("确认表单")
        footer.assertIsDisplayed()
        ui.onNodeWithText("末项").performScrollTo().assertIsDisplayed()
        footer.performTouchInput { click() }
        ui.runOnIdle { assertEquals(1, confirmed) }
    }
}
