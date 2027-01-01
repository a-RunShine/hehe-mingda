package edu.swun.aci.app.ui.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The custom splash frame clock must obey a live preference and the composition lifetime. */
@RunWith(AndroidJUnit4::class)
class ColdStartMotionBehaviorTest {
    @get:Rule val compose = createComposeRule()
    private val reduced = mutableStateOf(false)
    private val mounted = mutableStateOf(true)
    private val route = mutableStateOf(ColdStartRoute.LOGIN)
    private val events = mutableListOf<String>()

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                if (mounted.value) {
                    ColdStartLayer(
                        targetAt = { route.value },
                        loginLogoAt = { Rect(32f, 64f, 116f, 148f) },
                        onLoginRevealed = { events += "login-reveal" },
                        onFinished = { events += "finished" },
                        reducedMotion = reduced.value,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun turningMotionOffDuringFlightFinishesLoginHandoffOnceAndDoesNotRestart() {
        show()
        // The source enters its login flight at ~1668ms; do not wait for the normal 2448ms end.
        compose.mainClock.advanceTimeBy(1_820L)
        compose.runOnIdle { assertEquals(emptyList<String>(), events) }
        compose.runOnIdle { reduced.value = true }
        compose.mainClock.advanceTimeBy(64L)
        compose.runOnIdle { assertEquals(listOf("login-reveal", "finished"), events) }
        compose.runOnIdle { reduced.value = false }
        compose.mainClock.advanceTimeBy(3_000L)
        compose.runOnIdle { assertEquals(listOf("login-reveal", "finished"), events) }
    }

    @Test fun removingCoverageCancelsPendingCallbacksAndNextMountUsesCurrentRoute() {
        show()
        compose.mainClock.advanceTimeBy(120L)
        compose.runOnIdle { mounted.value = false }
        compose.mainClock.advanceTimeBy(3_000L)
        compose.runOnIdle { assertEquals(emptyList<String>(), events) }
        compose.runOnIdle {
            route.value = ColdStartRoute.HOME
            reduced.value = true
            mounted.value = true
        }
        compose.mainClock.advanceTimeBy(64L)
        compose.runOnIdle { assertEquals(listOf("finished"), events) }
    }
}
