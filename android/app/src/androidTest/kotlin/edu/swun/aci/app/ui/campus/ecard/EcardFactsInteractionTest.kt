package edu.swun.aci.app.ui.campus.ecard

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.campus.ecard.EcardBillProblem
import edu.swun.aci.campus.ecard.EcardBillReadout
import edu.swun.aci.campus.ecard.EcardSummary
import edu.swun.aci.campus.ecard.EcardTransaction
import edu.swun.aci.campus.ecard.EcardUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EcardFactsInteractionTest {
    @get:Rule val ui = createComposeRule()
    private val summary = EcardSummary(1234L, 100_000L)
    private val list get() = ui.onNodeWithTag("ecard-facts-list")

    private fun assertNoInventedEmptyBill() {
        ui.onNodeWithText("0 笔").assertDoesNotExist()
        ui.onNodeWithText("今日暂无消费记录").assertDoesNotExist()
    }

    @Test fun verifiedBalanceAndUnknownBillNeverRenderZeroThenRetryToKnownEmpty() {
        val state = mutableStateOf<EcardUiState>(EcardUiState.Loading)
        var refreshes = 0
        ui.setContent {
            ParityAppFrame {
                EcardScreen(state.value, onRefresh = {
                    refreshes++
                    state.value = EcardUiState.Loading
                }, onBack = {})
            }
        }
        ui.onNodeWithText("正在查询一卡通余额与今日账单…").assertExists()
        ui.onNodeWithText("0.00").assertDoesNotExist()
        ui.onNodeWithContentDescription("刷新一卡通").assertIsNotEnabled()
        assertNoInventedEmptyBill()

        ui.mainClock.autoAdvance = false
        ui.runOnIdle {
            state.value = EcardUiState.Ready(summary, EcardBillReadout.Unavailable(EcardBillProblem.READ_FAILED))
        }
        ui.mainClock.advanceTimeByFrame()
        assertNoInventedEmptyBill()
        ui.mainClock.autoAdvance = true
        list.performScrollToIndex(1)
        ui.onNodeWithText("12.34").assertIsDisplayed()
        list.performScrollToIndex(2)
        ui.onNodeWithText("未确认").assertIsDisplayed()
        assertNoInventedEmptyBill()
        list.performScrollToIndex(3)
        ui.onNodeWithText("今日账单查询失败，余额仍为已查询的结果").assertExists()
        ui.onNodeWithText("重试").assertIsEnabled().performClick()
        ui.runOnIdle { assertEquals(1, refreshes) }
        list.performScrollToIndex(1)
        ui.onNodeWithText("正在查询一卡通余额与今日账单…").assertIsDisplayed()
        assertNoInventedEmptyBill()

        ui.runOnIdle { state.value = EcardUiState.Ready(summary, EcardBillReadout.Loaded(emptyList())) }
        list.performScrollToIndex(2)
        ui.onNodeWithText("0 笔").assertIsDisplayed()
        list.performScrollToIndex(3)
        ui.onNodeWithText("今日暂无消费记录").assertIsDisplayed()
    }

    @Test fun twoIdenticalValidBillRowsKeepTheirCountAndBothCanBeLaidOut() {
        val row = EcardTransaction("演示", "terminal-fixture", 250L, "12:00", "消费", "测试窗口")
        ui.setContent {
            ParityAppFrame {
                EcardScreen(
                    state = EcardUiState.Ready(summary, EcardBillReadout.Loaded(listOf(row, row))),
                    onRefresh = {}, onBack = {},
                )
            }
        }
        list.performScrollToIndex(2)
        ui.onNodeWithText("2 笔").assertIsDisplayed()
        list.performScrollToIndex(4)
        // A duplicate LazyColumn key would abort layout when the second row is composed.
        ui.waitForIdle()
        ui.onNodeWithText("今日暂无消费记录").assertDoesNotExist()
    }
}
