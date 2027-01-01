package edu.swun.aci.app.ui.campus.ecard

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.campus.ecard.EcardPaymentCode
import edu.swun.aci.campus.ecard.EcardPaymentCodeState
import edu.swun.aci.campus.ecard.EcardUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic, nonpayable payload. No screenshots, real account, network request, or payment action. */
@RunWith(AndroidJUnit4::class)
class EcardFlipSecurityMotionTest {
    @get:Rule val ui = createComposeRule()
    private val flipped = mutableStateOf(true)
    private var frontRefreshes = 0
    private var payRefreshes = 0
    private lateinit var window: Window

    private fun show(initialBack: Boolean) {
        flipped.value = initialBack
        ui.setContent {
            ParityAppFrame {
                val context = LocalContext.current
                SideEffect { window = requireNotNull(context.activity()).window }
                EcardScreen(
                    state = EcardUiState.Error("测试一卡通"),
                    paymentCodeState = EcardPaymentCodeState.Ready(
                        paymentCode = EcardPaymentCode("TEST_MOTION_NOT_PAYABLE", 0L, 60_000L, isDemo = true),
                        remainingSeconds = 45,
                    ),
                    paymentCodeFlipped = flipped.value,
                    onPaymentCodeFlippedChange = { flipped.value = it },
                    onRefresh = { frontRefreshes++ },
                    onRefreshPaymentCode = { payRefreshes++ },
                    onBack = {},
                )
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
    }

    private fun secured(): Boolean =
        window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun setBack(back: Boolean) {
        ui.runOnIdle { flipped.value = back }
        ui.mainClock.advanceTimeBy(32L)
    }

    @Test fun closingImmediatelyRetiresRealBackFaceAndOldPaymentActions() {
        show(initialBack = true)
        ui.onNodeWithText("演示码").assertExists()
        ui.onNodeWithText("向商家展示扫码支付").assertExists()
        val oldRefresh = ui.onNodeWithText("刷新").fetchSemanticsNode().boundsInRoot.center
        ui.runOnIdle { assertTrue("Opening code must protect the window", secured()) }

        setBack(false)
        // This is deliberately before a normal spring can reach 90 degrees.
        ui.onNodeWithText("向商家展示扫码支付").assertDoesNotExist()
        ui.onNodeWithText("演示码").assertDoesNotExist()
        ui.onNodeWithText("刷新").assertDoesNotExist()
        val scale = Settings.Global.getFloat(
            InstrumentationRegistry.getInstrumentation().targetContext.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        )
        if (scale > 0f) ui.runOnIdle { assertTrue("Retiring surface must remain protected", secured()) }
        ui.onRoot().performTouchInput { click(oldRefresh) }
        ui.runOnIdle { assertEquals("A stale payment target must not refresh", 0, payRefreshes) }

        ui.mainClock.advanceTimeBy(1_200L)
        ui.onNodeWithText("测试一卡通").assertExists()
        ui.runOnIdle { assertFalse("Restore protection once front face settles", secured()) }
    }

    @Test fun openingRetiresOldFrontTargetsEvenBeforeTheSpringReachesMidpoint() {
        show(initialBack = false)
        val oldRetry = ui.onNodeWithText("重试").fetchSemanticsNode().boundsInRoot.center
        ui.onNodeWithText("测试一卡通").assertExists()

        setBack(true)
        ui.onNodeWithText("重试").assertDoesNotExist()
        ui.onRoot().performTouchInput { click(oldRetry) }
        ui.runOnIdle {
            assertEquals("An old front retry cannot run under the payment route", 0, frontRefreshes)
        }
        // A reduced-motion zero-duration close is valid if the tap is now on the current face.
        ui.mainClock.advanceTimeBy(1_200L)
        setBack(true)
        ui.mainClock.advanceTimeBy(1_200L)
        ui.onNodeWithText("演示码").assertExists()
        ui.runOnIdle { assertTrue(secured()) }
    }

    private tailrec fun Context.activity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }
}
