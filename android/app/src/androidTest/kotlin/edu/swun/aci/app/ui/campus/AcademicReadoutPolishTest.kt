package edu.swun.aci.app.ui.campus

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.ui.campus.calendar.CalendarScreen
import edu.swun.aci.app.ui.campus.exams.ExamScheduleScreen
import edu.swun.aci.app.ui.campus.exams.ExamScreenState
import edu.swun.aci.app.ui.campus.scores.ScoresScreen
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.calendar.CalendarBoard
import edu.swun.aci.campus.calendar.CalendarBoardBuilder
import edu.swun.aci.campus.calendar.CalendarCourse
import edu.swun.aci.campus.calendar.CalendarCourseSource
import edu.swun.aci.campus.calendar.CalendarFeed
import edu.swun.aci.campus.calendar.CalendarQuery
import edu.swun.aci.campus.calendar.CalendarScheduleTarget
import edu.swun.aci.campus.calendar.CalendarSource
import edu.swun.aci.campus.calendar.CalendarTerm
import edu.swun.aci.campus.exams.ExamFetch
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreCourse
import edu.swun.aci.campus.scores.ScoreTerm
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual page semantics, with gated synthetic data and zero network actions. */
@RunWith(AndroidJUnit4::class)
class AcademicReadoutPolishTest {
    @get:Rule val compose = createComposeRule()

    @Test fun scoresPendingThenFailureIsNotNoDataAndGradeOnlyIsNotZero() {
        val autumn = ScoreTerm("2026-2027-1", "秋季示例学期")
        val spring = ScoreTerm("2026-2027-2", "春季示例学期")
        val selected = mutableStateOf(autumn)
        val first = CompletableDeferred<Readout<ScoreBoard>>()
        val second = CompletableDeferred<Readout<ScoreBoard>>()
        val load: suspend (String) -> Readout<ScoreBoard> = {
            if (it == autumn.id) first.await() else second.await()
        }
        var retries = 0
        compose.setContent {
            ParityAppFrame {
                ScoresScreen(
                    terms = listOf(autumn, spring), selectedTermId = selected.value.id,
                    load = { Readout.Missing(ReadoutReason.NO_DATA) },
                    onSelectTerm = { selected.value = it },
                    onAction = { retries++ }, onBack = {}, loadAsync = load,
                )
            }
        }
        compose.onNodeWithText("单学期").assertIsDisplayed().performClick()
        compose.onNodeWithText("正在读取本学期成绩").assertIsDisplayed()
        compose.onNodeWithText("暂未同步到成绩数据").assertDoesNotExist()
        compose.onNodeWithText("重新同步").assertDoesNotExist()
        first.complete(Readout.Failed(ReadoutReason.TRANSPORT))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("成绩没取到").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("重试").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.onNodeWithText(spring.name).assertIsDisplayed().performClick()
        compose.onNodeWithText("正在读取本学期成绩").assertIsDisplayed()
        compose.onNodeWithText("成绩没取到").assertDoesNotExist()
        second.complete(Readout.Fresh(ScoreBoard.of(
            spring, published = true,
            courses = listOf(ScoreCourse("等级示例课", "必修", 2.0, null, grade = "合格")),
        )))
        compose.waitUntil(5_000) { compose.onAllNodesWithText("等级示例课").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("—", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("0.0", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("合格", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("隐藏分数").performClick()
        compose.onNodeWithText("合格", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("显示分数").assertExists()
    }

    @Test fun calendarDayRetiresOldDataAndOldScheduleTargetBeforeNewReply() {
        val today = LocalDate.of(2026, 11, 2)
        val next = LocalDate.of(2026, 11, 19)
        val term = CalendarTerm("2026-2027-1", "秋季示例学期", LocalDate.of(2026, 9, 7), 20)
        val feed = CalendarFeed.Loaded(CalendarSource(listOf(term)), Duration.ZERO)
        val courses = CalendarCourseSource { date, _ ->
            when (date) {
                today -> listOf(CalendarCourse("旧日课程", "示例一室", "1–2 节", "08:30"))
                next -> listOf(CalendarCourse("新日课程", "示例二室", "3–4 节", "10:25"))
                else -> emptyList()
            }
        }
        val releaseNext = CompletableDeferred<Unit>()
        val load: suspend (CalendarQuery) -> Readout<CalendarBoard> = { query ->
            if (query.selected != today) releaseNext.await()
            CalendarBoardBuilder.build(feed, query, courses)
        }
        var target: CalendarScheduleTarget? = null
        compose.setContent {
            ParityAppFrame {
                CalendarScreen(
                    today = today,
                    build = { Readout.Missing(ReadoutReason.NO_DATA) },
                    buildAsync = load, onBack = {},
                    onGoToSchedule = { target = it }, onAction = {},
                )
            }
        }
        val oldLabel = "去课表查看第 ${term.weekOf(today)} 周"
        val newLabel = "去课表查看第 ${term.weekOf(next)} 周"
        compose.waitUntil(5_000) { compose.onAllNodesWithText(oldLabel).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("旧日课程").assertExists()
        compose.onNodeWithText("19", useUnmergedTree = true).assertIsDisplayed().performClick()
        compose.onNodeWithText("正在读取校历").assertExists()
        compose.onNodeWithText("旧日课程").assertDoesNotExist()
        compose.onNodeWithText(oldLabel).assertDoesNotExist()
        compose.onNodeWithText("19", useUnmergedTree = true).assertIsDisplayed() // verified month stays usable
        compose.runOnIdle { assertEquals(null, target) }
        releaseNext.complete(Unit)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(newLabel).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("新日课程").assertExists()
        compose.onNodeWithText(newLabel).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(CalendarScheduleTarget(requireNotNull(term.weekOf(next)), term.id, term.name), target)
        }
    }

    @Test fun examProtocolMissingIsRetryableAndOnlyValidEmptyConfirmsNoExams() {
        val state = mutableStateOf<ExamScreenState>(ExamScreenState.Loading)
        var retries = 0
        compose.setContent {
            ParityAppFrame {
                ExamScheduleScreen(
                    terms = listOf("2026-2027-1"), selectedTermId = "2026-2027-1",
                    state = state.value, onSelectTerm = {}, onRetry = { retries++ }, onBack = {},
                    now = LocalDateTime.of(2026, 12, 31, 12, 0),
                )
            }
        }
        compose.onNodeWithText("本学期暂无考试安排").assertDoesNotExist()
        compose.runOnIdle { state.value = ExamScreenState.Loaded(ExamFetch.NoData) }
        compose.onNodeWithText("暂未取得考试安排").assertIsDisplayed()
        compose.onNodeWithText("本学期暂无考试安排").assertDoesNotExist()
        compose.onNodeWithText("重试").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            state.value = ExamScreenState.Loaded(ExamFetch.Ok(emptyList()))
        }
        compose.onNodeWithText("本学期暂无考试安排").assertIsDisplayed()
        compose.onNodeWithText("重试").assertDoesNotExist()
    }
}
