package edu.swun.aci.app.ui.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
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
}
