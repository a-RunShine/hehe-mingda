package edu.swun.aci.app.ui.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommonControlsAccessibilityTest {
    @get:Rule val ui = createComposeRule()

    @Test fun onboardingBackIsNamedReachableAndAbsentAtRoot() {
        val hasBack = mutableStateOf(true)
        var backs = 0
        ui.setContent {
            MaterialTheme { FlowTopBar(onBack = if (hasBack.value) ({ backs++ }) else null) }
        }
        val back = ui.onNodeWithContentDescription("返回")
        back.assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val bounds = back.getUnclippedBoundsInRoot()
        // Physical rounding can move an edge by <1dp on a noninteger density.
        assertTrue("actual back bounds=$bounds", bounds.right - bounds.left >= 47.dp && bounds.bottom - bounds.top >= 47.dp)
        back.performTouchInput { click(Offset(2f, center.y)) }
        ui.runOnIdle {
            assertEquals(1, backs)
            hasBack.value = false
        }
        back.assertDoesNotExist()
    }

    @Test fun secondaryBackAnnouncesButtonRoleAndInvokesOnce() {
        var backs = 0
        ui.setContent {
            MaterialTheme { SecondaryTopBar(title = "课程", backLabel = "我的", onBack = { backs++ }) }
        }
        val back = ui.onNodeWithText("我的")
        back.assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        back.performClick()
        ui.runOnIdle { assertEquals(1, backs) }
    }
}
