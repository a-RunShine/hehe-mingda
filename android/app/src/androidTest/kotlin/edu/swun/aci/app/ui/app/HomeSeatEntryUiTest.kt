package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeSeatEntryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun showsTheActualSeatAndNextStepWhenAppNotificationsAreUnavailable() {
        var opens = 0
        val item = SeatHomeItem("测试阅览室", "007", "10:00–12:00", "待签到", "本机签到参考 09:40–10:20")
        compose.setContent { HomeSeatEntry(listOf(SeatHomeSummary("今天 · 3月5日", listOf(item), "12:00–13:00 未订到"))) { opens++ } }
        listOf("我的图书馆预约", "测试阅览室 · 007 号", "待签到", "09:40–10:20", "12:00–13:00 未订到").forEach {
            compose.onNodeWithText(it, substring = true, useUnmergedTree = true).assertIsDisplayed()
        }
        compose.onNodeWithText("看记录", substring = true).performClick()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test fun localOnlyHomeReceiptIsLabelledWithoutClaimingLiveSchoolStatus() {
        val item = SeatHomeItem("测试阅览室", "007", "10:00–12:00", "待签到")
        compose.setContent { HomeSeatEntry(listOf(SeatHomeSummary("今天 · 3月5日", listOf(item)))) {} }
        compose.onNodeWithText("本机回执", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("10:00–12:00", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("已预约", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun unknownOnlyIsNotPresentedAsBookingOrTreatedAsEmpty() {
        compose.setContent { HomeSeatEntry(listOf(SeatHomeSummary("明天 · 3月6日", emptyList(), "预约结果待核对"))) {} }
        compose.onNodeWithText("预约结果待核对", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("看记录", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("已预约", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun noLocalReceiptKeepsTheExistingFindSeatEntry() {
        compose.setContent { HomeSeatEntry(emptyList()) {} }
        compose.onNodeWithText("图书馆 · 五区选座", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("我的图书馆预约", useUnmergedTree = true).assertDoesNotExist()
    }
    @Test fun homeReservationGrowthMovesTheNextHomeItemThroughAnIntermediatePosition() {
        val summaries = mutableStateOf<List<SeatHomeSummary>>(emptyList())
        val item = SeatHomeItem("测试阅览室", "007", "10:00–12:00", "待签到", "本机签到参考 09:40–10:20")
        compose.setContent {
            Column {
                HomeSeatEntry(summaries.value) {}
                Text("下方入口", Modifier.fillMaxWidth().testTag("home-next"))
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun y() = compose.onNodeWithTag("home-next").getUnclippedBoundsInRoot().top.value
        val before = y()
        compose.runOnIdle { summaries.value = listOf(SeatHomeSummary("今天 · 3月5日", listOf(item), null)) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(64L)
        compose.waitForIdle()
        val moving = y()
        compose.mainClock.advanceTimeBy(288L)
        compose.waitForIdle()
        val after = y()
        assertTrue("Home entry should move its next sibling, not snap: $before -> $moving -> $after",
            moving > before + 1f && moving < after - 1f)
        compose.onNodeWithText("图书馆 · 五区选座", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("我的图书馆预约", useUnmergedTree = true).assertIsDisplayed()
        compose.mainClock.autoAdvance = true
    }

}
