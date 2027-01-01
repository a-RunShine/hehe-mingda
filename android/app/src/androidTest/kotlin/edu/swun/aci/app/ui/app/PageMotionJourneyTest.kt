package edu.swun.aci.app.ui.app

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityFixture
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupController
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic UI only. The first test requires Android animator_duration_scale=1. */
@RunWith(AndroidJUnit4::class)
class PageMotionJourneyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewBannerMovesItsRealNeighborAndDepartedActionIsImmediatelyGone() {
        val preview = mutableStateOf(false)
        val controller = PopupController()
        var opens = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPopupController provides controller) {
                    ScheduleScreen(
                        semester = null, week = 1, maxWeek = 20, todayIndex = -1,
                        currentWeek = 1, syncing = false, termName = "测试学期",
                        isPreviewingOtherTerm = preview.value,
                        onOpenEmptyRooms = { opens++ }, onWeekChange = {}, onJumpToday = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun top() = compose.onNodeWithText("空教室").getUnclippedBoundsInRoot().top.value
        val before = top()
        compose.runOnIdle { preview.value = true }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(48)
        val middle = top()
        compose.mainClock.advanceTimeBy(800)
        val after = top()
        assertTrue("term banner neighbor before=$before mid=$middle end=$after",
            middle > before + .3f && middle < after - .3f)
        compose.runOnIdle { preview.value = false }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("正在预览", substring = true).assertDoesNotExist()
        compose.onNodeWithText("空教室").performClick()
        compose.mainClock.advanceTimeBy(800)
        compose.runOnIdle { assertEquals(1, opens) }
        assertEquals(before, top(), .7f)
    }

    @Test fun changingFeesDoesNotEraseAlreadyReadChartLabels() {
        val fee = mutableStateOf(ParityFixture.FEE)
        compose.setContent { MaterialTheme { TuitionInsight(ParityFixture.home.copy(annualFee = fee.value)) } }
        compose.waitForIdle()
        val heading = compose.onNodeWithText("本周每日上课价值")
        fun pixels(): Bitmap = heading.captureToImage().asAndroidBitmap()
        val original = pixels()
        // Uniform white would be a false pass if both captures were blank.
        val xs = IntArray(original.width * original.height)
        original.getPixels(xs, 0, original.width, 0, 0, original.width, original.height)
        assertTrue("Heading must already contain ink", xs.distinct().size > 2)
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { fee.value += 100 }
        compose.mainClock.advanceTimeByFrame()
        assertTrue("An unrelated fee refresh must not hide the existing heading", original.sameAs(pixels()))
    }

    @Test fun reducedMotionSettlesBeforeDelayedIntroAndDoesNotReplayOnRestore() {
        val reduced = mutableStateOf(false)
        val enabled = mutableStateOf(false)
        compose.setContent {
            val progress = rememberPageReveal(Unit, durationMs = 400, delayMs = 800,
                easing = LinearEasing, enabled = enabled.value, reducedMotion = reduced.value)
            Text("progress=${progress.value}")
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("progress=0.0").assertExists()
        compose.runOnIdle { enabled.value = true }
        compose.mainClock.advanceTimeBy(96)
        compose.onNodeWithText("progress=0.0").assertExists()
        compose.runOnIdle { reduced.value = true }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("progress=1.0").assertExists()
        compose.runOnIdle { reduced.value = false }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("progress=1.0").assertExists()
    }
}
