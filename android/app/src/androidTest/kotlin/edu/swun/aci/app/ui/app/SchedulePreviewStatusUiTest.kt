package edu.swun.aci.app.ui.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the schedule tab itself, not the term-picker sheet. All data is synthetic. */
@RunWith(AndroidJUnit4::class)
class SchedulePreviewStatusUiTest {
    @get:Rule val compose = createComposeRule()

    private val term = "2026-2027-2"

    private fun render(
        preview: BrowsingUiState,
        onCourse: (CourseScheduleItem) -> Unit = {},
    ) {
        val popups = PopupController()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPopupController provides popups) {
                    ScheduleScreen(
                        semester = (preview as? BrowsingUiState.Loaded)?.schedule,
                        week = 1,
                        maxWeek = 20,
                        todayIndex = -1,
                        currentWeek = -1,
                        syncing = false,
                        termName = "2026-2027 第2学期",
                        isPreviewingOtherTerm = true,
                        hideNonCurrentWeek = true,
                        previewStatus = preview,
                        onWeekChange = {},
                        onJumpToday = {},
                        onOpenCourse = { course, _ -> onCourse(course) },
                    )
                }
            }
        }
        compose.onNodeWithText("还没有你的课表").assertDoesNotExist()
    }

    @Test fun loadingIsVisibleOnTheScheduleTab() {
        render(BrowsingUiState.Loading(term, refreshing = false))
        compose.onNodeWithText("正在读取课表").assertIsDisplayed()
    }

    @Test fun validEmptyDoesNotAskUserToLogIn() {
        render(BrowsingUiState.EmptyUnpublished(term))
        compose.onNodeWithText("该学期暂无已排课程").assertIsDisplayed()
        compose.onNodeWithText("课表查询失败").assertDoesNotExist()
    }

    @Test fun expiredSessionExplainsRecoveryInsteadOfClaimingUnpublished() {
        val recovery = "教务登录已失效，请重新登录校园账号后刷新该学期课表。"
        render(BrowsingUiState.Error(term, recovery))
        compose.onNodeWithText("课表查询失败").assertIsDisplayed()
        compose.onNodeWithText(recovery).assertIsDisplayed()
        compose.onNodeWithText("该学期暂无已排课程").assertDoesNotExist()
    }

    @Test fun loadedFutureMeetingCanBeReadAndOpenedFromWeekGrid() {
        val future = CourseScheduleItem(
            kcm = "未来示例课", jxbid = "SYNTHETIC-FUTURE", skxq = 1,
            ksjc = "1", jsjc = "2", kssj = "08:30", jssj = "10:05", zcmc = "1周",
            jasmc = "示例教室", jsxm = "示例老师",
        )
        val schedule = SemesterSchedule(theorySchedule = listOf(future))
        var selected: CourseScheduleItem? = null
        render(BrowsingUiState.Loaded(term, schedule, maxWeek = 20, syncedAtEpochMillis = 1L)) {
            selected = it
        }
        compose.onNodeWithText("月", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("未来示例课").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(future, selected) }
    }
}
