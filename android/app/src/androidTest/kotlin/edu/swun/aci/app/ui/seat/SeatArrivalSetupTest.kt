package edu.swun.aci.app.ui.seat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Fresh test app without account, markers or location permissions. */
@RunWith(AndroidJUnit4::class)
class SeatArrivalSetupTest {
    @get:Rule val compose = createComposeRule()

    @Test fun receiptRechecksOnlyAfterActuallyReturning() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        var queries = 0
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                SeatReceiptResumeRefresh { queries++ }
            }
        }
        compose.runOnIdle {
            assertEquals(0, queries)
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
            assertEquals(1, queries)
        }
    }

    @Test fun setupIsOptionalAndExplainsWhatLocationActuallyDoes() {
        compose.setContent { ParityAppFrame { SeatArrivalSetup() } }
        compose.onNodeWithText("到馆提醒 · 未开启").assertIsDisplayed().performClick()
        compose.onNodeWithText("位置仅保存在本机", substring = true).assertIsDisplayed()
        compose.onNodeWithText("需要现场验证时仍按学习通提示办理", substring = true).assertIsDisplayed()
        compose.onNodeWithText("允许精确定位").assertIsDisplayed()
        compose.onNodeWithText("收起到馆提醒设置").performClick()
        compose.onNodeWithText("允许精确定位").assertDoesNotExist()
    }
}
